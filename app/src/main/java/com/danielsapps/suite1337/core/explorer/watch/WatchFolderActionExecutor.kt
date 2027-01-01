package com.danielsapps.suite1337.core.explorer.watch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class WatchFolderExecutionReport(
    val processedCount: Int,
    val skippedCount: Int,
    val failedCount: Int
)

/**
 * Executes a [WatchFolderRule] safely against matching files in a local folder:
 * - Atomic `.1337part` staging wrapped in [WatchFolderLoopGuard.withSelfWriteSuppressed]
 * - Skips ignored temp/hidden/metadata names and unchanged entries already in [WatchFolderLoopGuard.ledger]
 * - Publishes live progress + terminal status to [UnifiedEditConversionRegistry] (Tabs 2 & 3)
 */
class WatchFolderActionExecutor(
    private val loopGuard: WatchFolderLoopGuard,
    private val ruleRepository: WatchFolderRuleRepository,
    private val editConversionRegistry: UnifiedEditConversionRegistry? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    suspend fun executeRule(
        rule: WatchFolderRule,
        bypassDebounce: Boolean = false
    ): WatchFolderExecutionReport = withContext(Dispatchers.IO) {
        val dir = File(rule.watchedDirPath)
        if (!dir.isDirectory) return@withContext WatchFolderExecutionReport(0, 0, 0)

        val candidates = dir.listFiles().orEmpty()
            .filter { file ->
                file.isFile &&
                    !WatchFolderLoopGuard.isIgnoredFileName(file.name) &&
                    WatchFolderRuleCodec.matchesGlob(file.name, rule.globPattern) &&
                    !loopGuard.isSelfWriteSuppressed(file) &&
                    !loopGuard.ledger.wasProcessedUnchanged(rule.id, file) &&
                    (bypassDebounce || loopGuard.debouncer.isReady(file, rule.debounceSeconds))
            }
            .sortedBy { it.name.lowercase(Locale.US) }

        if (candidates.isEmpty()) return@withContext WatchFolderExecutionReport(0, 0, 0)

        val jobId = "wfjob_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val startedAt = clockMs()
        publishJob(
            jobId = jobId,
            rule = rule,
            state = EditConversionJobState.RUNNING,
            done = 0,
            total = candidates.size,
            failed = 0,
            activePath = dir.absolutePath,
            createdAtMs = startedAt
        )

        var processed = 0
        var skipped = 0
        var failed = 0
        var lastError: String? = null

        try {
            candidates.forEachIndexed { idx, srcFile ->
                coroutineContext.ensureActive()
                try {
                    val outFile = processSingleFile(rule, srcFile)
                    if (outFile == null) {
                        skipped++
                    } else {
                        processed++
                        loopGuard.ledger.markProcessed(rule.id, outFile)
                        loopGuard.ledger.markProcessed(rule.id, srcFile)
                        loopGuard.debouncer.forget(srcFile)
                        if (rule.deleteSourceAfterSuccess &&
                            outFile.exists() &&
                            WatchFolderLoopGuard.canonicalKey(outFile) != WatchFolderLoopGuard.canonicalKey(srcFile)
                        ) {
                            loopGuard.markSelfWrite(srcFile)
                            runCatching { srcFile.delete() }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    failed++
                    lastError = t.message
                }
                publishJob(
                    jobId = jobId,
                    rule = rule,
                    state = EditConversionJobState.RUNNING,
                    done = idx + 1,
                    total = candidates.size,
                    failed = failed,
                    activePath = srcFile.name,
                    createdAtMs = startedAt
                )
            }
            ruleRepository.recordRuleRun(rule.id, clockMs())
            val terminalState = if (failed > 0 && processed == 0) EditConversionJobState.FAILED else EditConversionJobState.COMPLETED
            publishJob(
                jobId = jobId,
                rule = rule,
                state = terminalState,
                done = candidates.size,
                total = candidates.size,
                failed = failed,
                activePath = dir.absolutePath,
                createdAtMs = startedAt,
                errorDetail = lastError
            )
        } catch (ce: CancellationException) {
            publishJob(
                jobId = jobId,
                rule = rule,
                state = EditConversionJobState.CANCELLED,
                done = processed + skipped + failed,
                total = candidates.size,
                failed = failed,
                activePath = dir.absolutePath,
                createdAtMs = startedAt
            )
            throw ce
        }
        WatchFolderExecutionReport(processed, skipped, failed)
    }

    private suspend fun processSingleFile(rule: WatchFolderRule, srcFile: File): File? = when (rule.action) {
        WatchFolderAction.STRIP_EXIF_GPS -> stripExifAndGps(rule, srcFile)
        WatchFolderAction.CONVERT_FORMAT -> convertImageFormat(rule, srcFile)
        WatchFolderAction.COMPRESS_ARCHIVE -> compressToZip(rule, srcFile)
        WatchFolderAction.SORT_TO_SUBFOLDER -> sortToSubfolder(rule, srcFile)
    }

    private suspend fun stripExifAndGps(rule: WatchFolderRule, srcFile: File): File? {
        val ext = srcFile.extension.lowercase(Locale.US)
        if (ext !in EXIF_SUPPORTED_EXTS) return null
        val targetDir = resolveOutputDir(rule, srcFile, defaultSubdir = "Cleaned")
        targetDir.mkdirs()
        val outFile = resolveCollisionFree(targetDir, srcFile.name, allowSameAsSource = false, srcFile = srcFile)
        val partFile = File(targetDir, ".${outFile.name}.1337part")
        return loopGuard.withSelfWriteSuppressed(outFile) {
            srcFile.copyTo(partFile, overwrite = true)
            val exif = ExifInterface(partFile.absolutePath)
            SENSITIVE_EXIF_TAGS.forEach { tag -> exif.setAttribute(tag, null) }
            exif.saveAttributes()
            atomicReplace(partFile, outFile)
            outFile
        }
    }

    private suspend fun convertImageFormat(rule: WatchFolderRule, srcFile: File): File? {
        val srcExt = srcFile.extension.lowercase(Locale.US)
        if (srcExt !in CONVERT_SOURCE_EXTS) return null
        val targetExt = rule.targetFormat.lowercase(Locale.US).trimStart('.').ifBlank { "webp" }
        val compressFormat = when (targetExt) {
            "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP_LOSSY
            else -> return null
        }
        val targetDir = resolveOutputDir(rule, srcFile, defaultSubdir = "Converted")
        targetDir.mkdirs()
        val desiredName = "${srcFile.nameWithoutExtension}.$targetExt"
        val outFile = resolveCollisionFree(targetDir, desiredName, allowSameAsSource = false, srcFile = srcFile)
        val partFile = File(targetDir, ".${outFile.name}.1337part")
        return loopGuard.withSelfWriteSuppressed(outFile) {
            val bmp = BitmapFactory.decodeFile(srcFile.absolutePath) ?: return@withSelfWriteSuppressed null
            try {
                FileOutputStream(partFile).use { fos ->
                    if (!bmp.compress(compressFormat, 88, fos)) {
                        throw IllegalStateException("Bitmap compression failed for ${srcFile.name}")
                    }
                    fos.flush()
                }
            } finally {
                bmp.recycle()
            }
            atomicReplace(partFile, outFile)
            outFile
        }
    }

    private suspend fun compressToZip(rule: WatchFolderRule, srcFile: File): File {
        val targetDir = resolveOutputDir(rule, srcFile, defaultSubdir = "Archives")
        targetDir.mkdirs()
        val desiredName = "${srcFile.nameWithoutExtension}.zip"
        val outFile = resolveCollisionFree(targetDir, desiredName, allowSameAsSource = false, srcFile = srcFile)
        val partFile = File(targetDir, ".${outFile.name}.1337part")
        return loopGuard.withSelfWriteSuppressed(outFile) {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(partFile))).use { zos ->
                zos.putNextEntry(ZipEntry(srcFile.name))
                BufferedInputStream(FileInputStream(srcFile), 64 * 1024).use { bis ->
                    bis.copyTo(zos, 64 * 1024)
                }
                zos.closeEntry()
            }
            atomicReplace(partFile, outFile)
            outFile
        }
    }

    private suspend fun sortToSubfolder(rule: WatchFolderRule, srcFile: File): File {
        val baseDir = rule.outputDirPath.trim().takeIf { it.isNotBlank() }?.let(::File)
            ?: File(rule.watchedDirPath)
        val relSub = resolveSortSubfolder(rule.sortTemplate, srcFile)
        val targetDir = File(baseDir, relSub).canonicalFile
        val canonicalBase = baseDir.canonicalFile
        require(targetDir.path.startsWith(canonicalBase.path)) { "Sort template escapes output folder." }
        targetDir.mkdirs()
        val outFile = resolveCollisionFree(targetDir, srcFile.name, allowSameAsSource = false, srcFile = srcFile)
        val partFile = File(targetDir, ".${outFile.name}.1337part")
        return loopGuard.withSelfWriteSuppressed(outFile) {
            srcFile.copyTo(partFile, overwrite = true)
            atomicReplace(partFile, outFile)
            outFile
        }
    }

    private fun resolveOutputDir(rule: WatchFolderRule, srcFile: File, defaultSubdir: String): File {
        val custom = rule.outputDirPath.trim()
        return if (custom.isNotBlank()) File(custom) else File(srcFile.parentFile ?: File(rule.watchedDirPath), defaultSubdir)
    }

    private fun resolveCollisionFree(
        targetDir: File,
        desiredName: String,
        allowSameAsSource: Boolean,
        srcFile: File
    ): File {
        val base = File(targetDir, desiredName)
        if (!base.exists() || (allowSameAsSource && WatchFolderLoopGuard.canonicalKey(base) == WatchFolderLoopGuard.canonicalKey(srcFile))) {
            return base
        }
        val stem = desiredName.substringBeforeLast('.')
        val ext = desiredName.substringAfterLast('.', "")
        val dotExt = if (ext.isEmpty()) "" else ".$ext"
        var n = 2
        while (n < 10_000) {
            val cand = File(targetDir, "$stem ($n)$dotExt")
            if (!cand.exists()) return cand
            n++
        }
        return File(targetDir, "${stem}_${UUID.randomUUID().toString().take(6)}$dotExt")
    }

    private fun atomicReplace(partFile: File, targetFile: File) {
        try {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Throwable) {
            Files.move(partFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun publishJob(
        jobId: String,
        rule: WatchFolderRule,
        state: EditConversionJobState,
        done: Int,
        total: Int,
        failed: Int,
        activePath: String,
        createdAtMs: Long,
        errorDetail: String? = null
    ) {
        val reg = editConversionRegistry ?: return
        val pct = if (total > 0) ((done * 100) / total).coerceIn(0, 100) else 0
        reg.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.WATCH_FOLDER_AUTOMATION,
                rootLabel = rule.name,
                activePath = activePath,
                state = state,
                percent = pct,
                unitsDone = done,
                unitsTotal = total,
                itemsDone = done,
                itemsTotal = total,
                failedItems = failed,
                errorDetail = errorDetail,
                createdAtMs = createdAtMs,
                updatedAtMs = clockMs()
            )
        )
    }

    companion object {
        private val EXIF_SUPPORTED_EXTS = setOf("jpg", "jpeg", "png", "webp")
        private val CONVERT_SOURCE_EXTS = setOf("jpg", "jpeg", "png", "webp", "bmp")

        private val SENSITIVE_EXIF_TAGS = listOf(
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_PROCESSING_METHOD,
            ExifInterface.TAG_GPS_IMG_DIRECTION,
            ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
            ExifInterface.TAG_GPS_SPEED,
            ExifInterface.TAG_GPS_SPEED_REF,
            ExifInterface.TAG_BODY_SERIAL_NUMBER,
            ExifInterface.TAG_LENS_SERIAL_NUMBER,
            ExifInterface.TAG_CAMERA_OWNER_NAME,
            ExifInterface.TAG_MAKER_NOTE,
            ExifInterface.TAG_IMAGE_UNIQUE_ID
        )

        fun resolveSortSubfolder(template: String, file: File): String {
            val ext = file.extension.lowercase(Locale.US).ifBlank { "other" }
            val fmt = MediaFormatRegistry.resolve(extension = ext, mimeType = null)
            val category = when {
                fmt?.isImage == true -> "Images"
                fmt?.isVideo == true -> "Videos"
                fmt?.isAudioLike == true -> "Audio"
                ext in setOf("pdf", "doc", "docx", "txt", "md", "epub", "cbz", "cbr", "xlsx", "pptx") -> "Documents"
                ext in setOf("zip", "7z", "rar", "tar", "gz", "bz2", "xz", "zst") -> "Archives"
                else -> "Other"
            }
            val ym = SimpleDateFormat("yyyy-MM", Locale.US).format(Date(file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()))
            val raw = template.ifBlank { "{category}/{yyyy-mm}" }
                .replace("{ext}", ext, ignoreCase = true)
                .replace("{category}", category, ignoreCase = true)
                .replace("{yyyy-mm}", ym, ignoreCase = true)
            return raw.replace('\\', '/')
                .split('/')
                .map { it.trim().replace(Regex("""[<>:"|?*]"""), "_") }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
                .joinToString("/")
                .ifBlank { category }
        }
    }
}
