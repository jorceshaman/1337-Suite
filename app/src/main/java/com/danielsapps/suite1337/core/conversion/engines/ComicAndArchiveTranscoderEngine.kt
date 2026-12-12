package com.danielsapps.suite1337.core.conversion.engines

import android.content.Context
import android.os.StatFs
import com.danielsapps.suite1337.core.conversion.ComicPageTranscodeFormat
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.documents.pdf.PdfDocumentSession
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.explorer.archive.ArchiveInsufficientSpaceException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSpaceChecker
import com.danielsapps.suite1337.core.explorer.archive.LibarchiveNativeBridge
import com.danielsapps.suite1337.core.explorer.archive.SevenZipNativeBridge
import com.danielsapps.suite1337.core.explorer.archive.SevenZipNativeEngine
import com.danielsapps.suite1337.core.explorer.archive.ZstdNativeBridge
import kotlinx.coroutines.Job
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicArchiveHelpers
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile as Zip4jFile
import net.lingala.zip4j.io.outputstream.ZipOutputStream as Zip4jOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Comic & streaming archive transcoder:
 * - Repacks `.cbr` (RAR4 & RAR5), `.cb7`, `.cbt`, `.cbz`, `.pdf`, or image folders -> `.cbz`
 *   preserving `ComicInfo.xml` verbatim with optional single-pass WebP/AVIF page transcoding & downscaling.
 * - Stream-transcodes `.rar`/`.rar5`, `.7z`, `.tar`, `.tar.gz`, `.tar.bz2`, `.tar.xz`, `.tar.zst`,
 *   and `.zip` -> `.zip`, `.7z`, or `.tar.zst` with `StatFs` preflight guards, zip-slip blocking,
 *   and optional AES-256 encryption.
 */
object ComicAndArchiveTranscoderEngine {

    private const val COPY_BUF_BYTES = 64 * 1024
    private const val SAFETY_HEADROOM_BYTES = 8L * 1024L * 1024L

    suspend fun repackComicToCbz(
        context: Context?,
        sourceFile: File,
        sourceExt: String,
        options: ConversionOptions,
        outputFile: File,
        scratchDir: File,
        password: CharArray? = null,
        pageTranscoder: (suspend (src: File, srcExt: String, fmt: ImageOutputFormat, quality: Int, maxEdge: Int, out: File) -> Unit)? = null,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val ext = sourceExt.lowercase(Locale.US)
        val stage = File(scratchDir, "cbz_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val extractedDir = File(stage, "in").apply { mkdirs() }
            if (sourceFile.isDirectory) {
                sourceFile.walkTopDown()
                    .filter { it.isFile }
                    .forEach { file ->
                        val rel = file.relativeTo(sourceFile).invariantSeparatorsPath
                        val safe = ArchiveSecurityValidator.sanitizeEntryPathOrNull(rel) ?: return@forEach
                        val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(extractedDir, safe)
                        dst.parentFile?.mkdirs()
                        file.inputStream().use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
                    }
            } else if (ext == "pdf") {
                extractPdfPagesForComic(context, sourceFile, extractedDir)
            } else {
                ensureLocalDiskSpace(scratchDir, (sourceFile.length() * 2L).coerceAtLeast(SAFETY_HEADROOM_BYTES))
                extractAnyArchiveToDir(sourceFile, ext, extractedDir, password)
            }
            packDirectoryToCbz(
                sourceDir = extractedDir,
                outputFile = outputFile,
                options = options,
                scratchDir = stage,
                pageTranscoder = pageTranscoder,
                onProgress = onProgress
            )
        } finally {
            stage.deleteRecursively()
        }
    }

    suspend fun packDirectoryToCbz(
        sourceDir: File,
        outputFile: File,
        options: ConversionOptions,
        scratchDir: File,
        pageTranscoder: (suspend (src: File, srcExt: String, fmt: ImageOutputFormat, quality: Int, maxEdge: Int, out: File) -> Unit)? = null,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val allFiles = sourceDir.walkTopDown().filter { it.isFile }.toList()
        val comicInfoFile = allFiles.firstOrNull { it.name.equals("ComicInfo.xml", ignoreCase = true) }
        val pageEntries = allFiles
            .map { file -> file.relativeTo(sourceDir).invariantSeparatorsPath to file }
            .filter { (rel, _) -> ComicArchiveHelpers.isComicImageEntry(rel) }
            .sortedWith { a, b -> ComicArchiveHelpers.compareNaturalPaths(a.first, b.first) }

        if (pageEntries.isEmpty()) {
            throw IOException("No image pages found to pack into CBZ.")
        }

        val estimatedBytes = pageEntries.sumOf { it.second.length() }
        ensureLocalDiskSpace(outputFile.parentFile ?: scratchDir, estimatedBytes + SAFETY_HEADROOM_BYTES)

        val targetFmt: ImageOutputFormat? = when (options.comicPageFormat) {
            ComicPageTranscodeFormat.ORIGINAL -> null
            ComicPageTranscodeFormat.WEBP -> ImageOutputFormat.WEBP
            ComicPageTranscodeFormat.AVIF -> ImageOutputFormat.AVIF
        }

        outputFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile), COPY_BUF_BYTES)).use { zos ->
            comicInfoFile?.let { info ->
                val infoBytes = info.readBytes()
                val entry = ZipEntry("ComicInfo.xml")
                zos.putNextEntry(entry)
                zos.write(infoBytes)
                zos.closeEntry()
            }

            pageEntries.forEachIndexed { idx, (relPath, srcFile) ->
                coroutineContext.ensureActive()
                val safeRel = ArchiveSecurityValidator.sanitizeEntryPathOrNull(relPath) ?: return@forEachIndexed
                val srcExt = safeRel.substringAfterLast('.', "").lowercase(Locale.US)
                val stem = safeRel.substringBeforeLast('.')

                if (targetFmt != null && pageTranscoder != null) {
                    val tmpPage = File(scratchDir, "page_${idx}.${targetFmt.extension}")
                    try {
                        pageTranscoder(srcFile, srcExt, targetFmt, options.quality, options.comicMaxEdgePx, tmpPage)
                        val outName = "$stem.${targetFmt.extension}"
                        val entry = ZipEntry(outName)
                        zos.putNextEntry(entry)
                        tmpPage.inputStream().use { it.copyTo(zos, COPY_BUF_BYTES) }
                        zos.closeEntry()
                    } finally {
                        tmpPage.delete()
                    }
                } else {
                    val data = srcFile.readBytes()
                    val entry = ZipEntry(safeRel).apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    }
                    zos.putNextEntry(entry)
                    zos.write(data)
                    zos.closeEntry()
                }
                onProgress(((idx + 1) * 100) / pageEntries.size)
            }
            zos.finish()
        }
    }

    suspend fun transcodeArchive(
        sourceFile: File,
        sourceExt: String,
        targetId: String,
        options: ConversionOptions,
        outputFile: File,
        scratchDir: File,
        sourcePassword: CharArray? = null,
        outputPassword: CharArray? = null,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val stage = File(scratchDir, "arch_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val extractedDir = File(stage, "extracted").apply { mkdirs() }
            ensureLocalDiskSpace(scratchDir, (sourceFile.length() * 2L).coerceAtLeast(SAFETY_HEADROOM_BYTES))
            onProgress(10)
            extractAnyArchiveToDir(sourceFile, sourceExt, extractedDir, sourcePassword)
            onProgress(50)

            val files = extractedDir.walkTopDown()
                .filter { it.isFile }
                .mapNotNull { f ->
                    val rel = f.relativeTo(extractedDir).invariantSeparatorsPath
                    ArchiveSecurityValidator.sanitizeEntryPathOrNull(rel)?.let { it to f }
                }
                .sortedBy { it.first }
                .toList()
            val totalBytes = files.sumOf { it.second.length() }
            ensureLocalDiskSpace(outputFile.parentFile ?: scratchDir, totalBytes + SAFETY_HEADROOM_BYTES)

            outputFile.parentFile?.mkdirs()
            val effectivePwd = if (options.encryptArchiveAes256 && outputPassword != null && outputPassword.isNotEmpty()) {
                outputPassword
            } else {
                null
            }
            when (targetId) {
                FormatConversionRegistry.ARCH_ZIP -> writeZip4jArchive(files, outputFile, effectivePwd, totalBytes) { pct ->
                    onProgress(50 + pct / 2)
                }
                FormatConversionRegistry.ARCH_7Z -> {
                    val items = files.map { (rel, f) ->
                        SevenZipNativeEngine.SevenZipCreateEntry(
                            archiveEntryPath = rel,
                            isDirectory = false,
                            sizeBytes = f.length(),
                            lastModifiedMs = f.lastModified(),
                            openInputStream = { f.inputStream() }
                        )
                    }
                    val created = SevenZipNativeEngine.createSevenZNative(
                        stageDir = stage,
                        archiveName = "out.7z",
                        items = items,
                        level = ArchiveCompressionLevel.NORMAL,
                        password = effectivePwd?.copyOf(),
                        splitSizeBytes = null,
                        totalBytes = totalBytes,
                        onProgress = { prog -> onProgress(50 + prog.percent / 2) }
                    )
                    val first = created.firstOrNull() ?: throw IOException("7z encoder produced no archive file.")
                    first.inputStream().use { inp -> outputFile.outputStream().use { out -> inp.copyTo(out) } }
                }
                FormatConversionRegistry.ARCH_TAR_ZST -> {
                    writeTarZstArchive(files, outputFile, totalBytes) { pct ->
                        onProgress(50 + pct / 2)
                    }
                }
                else -> throw IOException("Unsupported archive target: $targetId")
            }
            onProgress(100)
        } finally {
            stage.deleteRecursively()
        }
    }

    internal suspend fun extractAnyArchiveToDir(
        archiveFile: File,
        sourceExt: String,
        targetDir: File,
        password: CharArray?
    ) {
        val format = ArchiveFormatDetector.detectFormat("file.$sourceExt")
            ?: when (sourceExt.lowercase(Locale.US)) {
                "rar5", "cbr" -> ArchiveFormat.RAR
                "cb7" -> ArchiveFormat.SEVEN_Z
                "cbt" -> ArchiveFormat.TAR
                "cbz" -> ArchiveFormat.ZIP
                else -> throw IOException("Unsupported archive format: $sourceExt")
            }
        when (format) {
            ArchiveFormat.ZIP -> extractZipFile(archiveFile, targetDir, password)
            ArchiveFormat.RAR -> extractRarViaLibarchive(archiveFile, targetDir, password)
            ArchiveFormat.SEVEN_Z -> {
                if (SevenZipNativeBridge.isAvailable()) {
                    val entries = SevenZipNativeEngine.listEntries(listOf(archiveFile), format, password)
                    for (entry in entries) {
                        coroutineContext.ensureActive()
                        if (entry.isDirectory) continue
                        val safe = ArchiveSecurityValidator.sanitizeEntryPath(entry.entryPath).joinToString("/")
                        val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
                        dst.parentFile?.mkdirs()
                        SevenZipNativeEngine.extractEntryToFile(listOf(archiveFile), format, entry.entryPath, password, dst)
                    }
                } else {
                    throw IOException("7-Zip native library is unavailable on this runtime.")
                }
            }
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ, ArchiveFormat.TAR_ZST -> {
                extractTarStream(archiveFile, format, targetDir)
            }
            else -> throw IOException("Archive extraction not supported for $format")
        }
    }

    private suspend fun extractZipFile(file: File, targetDir: File, password: CharArray?) {
        val zip4j = if (password != null && password.isNotEmpty()) {
            Zip4jFile(file, password)
        } else {
            Zip4jFile(file)
        }
        if (runCatching { zip4j.fileHeaders.isNotEmpty() }.getOrDefault(false)) {
            for (header in zip4j.fileHeaders) {
                coroutineContext.ensureActive()
                if (header.isDirectory) continue
                val safe = ArchiveSecurityValidator.sanitizeEntryPath(header.fileName).joinToString("/")
                val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
                dst.parentFile?.mkdirs()
                zip4j.getInputStream(header).use { inp ->
                    dst.outputStream().buffered().use { out -> inp.copyTo(out, COPY_BUF_BYTES) }
                }
            }
            return
        }
        ZipInputStream(BufferedInputStream(FileInputStream(file), COPY_BUF_BYTES)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                coroutineContext.ensureActive()
                if (!entry.isDirectory) {
                    val safe = ArchiveSecurityValidator.sanitizeEntryPath(entry.name).joinToString("/")
                    val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
                    dst.parentFile?.mkdirs()
                    dst.outputStream().buffered().use { out -> zis.copyTo(out, COPY_BUF_BYTES) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private suspend fun extractRarViaLibarchive(file: File, targetDir: File, password: CharArray?) {
        if (!LibarchiveNativeBridge.isAvailable()) {
            throw IOException("BSD libarchive engine is unavailable on this runtime.")
        }
        val activeJob = coroutineContext[Job]
        LibarchiveNativeBridge.extractAll(listOf(file), password) { rawEntryPath, isDirectory, _, entryStream ->
            activeJob?.ensureActive()
            val safe = ArchiveSecurityValidator.sanitizeEntryPath(rawEntryPath).joinToString("/")
            if (!isDirectory && entryStream != null) {
                val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
                dst.parentFile?.mkdirs()
                entryStream.use { inp ->
                    dst.outputStream().buffered().use { out -> inp.copyTo(out, COPY_BUF_BYTES) }
                }
            }
        }
    }

    private suspend fun extractTarStream(file: File, format: ArchiveFormat, targetDir: File) {
        BufferedInputStream(FileInputStream(file), COPY_BUF_BYTES).use { raw ->
            val decomp: InputStream = when (format) {
                ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(raw)
                ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(raw)
                ArchiveFormat.TAR_XZ -> XZCompressorInputStream(raw)
                ArchiveFormat.TAR_ZST -> {
                    ZstdNativeBridge.ensureLoaded()
                    ZstdInputStream(raw)
                }
                else -> raw
            }
            TarArchiveInputStream(decomp).use { tis ->
                var entry = tis.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    if (!entry.isDirectory) {
                        val safe = ArchiveSecurityValidator.sanitizeEntryPath(entry.name).joinToString("/")
                        val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
                        dst.parentFile?.mkdirs()
                        dst.outputStream().buffered().use { out -> tis.copyTo(out, COPY_BUF_BYTES) }
                    }
                    entry = tis.nextEntry
                }
            }
        }
    }

    private suspend fun writeZip4jArchive(
        files: List<Pair<String, File>>,
        outputFile: File,
        password: CharArray?,
        totalBytes: Long,
        onPct: (Int) -> Unit
    ) {
        val hasPwd = password != null && password.isNotEmpty()
        var written = 0L
        BufferedOutputStream(FileOutputStream(outputFile), COPY_BUF_BYTES).use { bos ->
            val zos = if (hasPwd) Zip4jOutputStream(bos, password) else Zip4jOutputStream(bos)
            zos.use { zipOut ->
                for ((rel, file) in files) {
                    coroutineContext.ensureActive()
                    val params = ZipParameters().apply {
                        fileNameInZip = rel
                        compressionMethod = CompressionMethod.DEFLATE
                        compressionLevel = CompressionLevel.NORMAL
                        if (hasPwd) {
                            isEncryptFiles = true
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                            aesVersion = AesVersion.TWO
                        }
                    }
                    zipOut.putNextEntry(params)
                    file.inputStream().use { inp ->
                        val buf = ByteArray(COPY_BUF_BYTES)
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            zipOut.write(buf, 0, r)
                            written += r
                            if (totalBytes > 0L) onPct(((written * 100L) / totalBytes).toInt().coerceIn(0, 100))
                        }
                    }
                    zipOut.closeEntry()
                }
            }
        }
    }

    private suspend fun writeTarZstArchive(
        files: List<Pair<String, File>>,
        outputFile: File,
        totalBytes: Long,
        onPct: (Int) -> Unit
    ) {
        ZstdNativeBridge.ensureLoaded()
        var written = 0L
        BufferedOutputStream(FileOutputStream(outputFile), COPY_BUF_BYTES).use { bos ->
            ZstdOutputStream(bos, 3).use { zstOut ->
                TarArchiveOutputStream(zstOut).use { tarOut ->
                    tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    tarOut.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                    for ((rel, file) in files) {
                        coroutineContext.ensureActive()
                        val entry = TarArchiveEntry(rel).apply {
                            size = file.length()
                            setModTime(file.lastModified())
                        }
                        tarOut.putArchiveEntry(entry)
                        file.inputStream().use { inp ->
                            val buf = ByteArray(COPY_BUF_BYTES)
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                tarOut.write(buf, 0, r)
                                written += r
                                if (totalBytes > 0L) onPct(((written * 100L) / totalBytes).toInt().coerceIn(0, 100))
                            }
                        }
                        tarOut.closeArchiveEntry()
                    }
                    tarOut.finish()
                }
            }
        }
    }

    private suspend fun extractPdfPagesForComic(
        context: Context?,
        pdfFile: File,
        targetDir: File
    ) {
        var rendered = false
        if (context != null) {
            rendered = runCatching {
                val pfd = android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                pfd.use { descriptor ->
                    val core = io.legere.pdfiumandroid.PdfiumCore()
                    val doc = core.newDocument(descriptor)
                    try {
                        val count = doc.getPageCount()
                        for (idx in 0 until count) {
                            coroutineContext.ensureActive()
                            val page = doc.openPage(idx) ?: continue
                            page.use { p ->
                                val pw = p.getPageWidthPoint().coerceAtLeast(1)
                                val ph = p.getPageHeightPoint().coerceAtLeast(1)
                                val scale = minOf(2.5f, 1600f / maxOf(pw, ph).toFloat()).coerceAtLeast(0.2f)
                                val bw = (pw * scale).toInt().coerceAtLeast(16)
                                val bh = (ph * scale).toInt().coerceAtLeast(16)
                                val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
                                try {
                                    bmp.eraseColor(android.graphics.Color.WHITE)
                                    p.renderPageBitmap(bmp, 0, 0, bw, bh, renderAnnot = true)
                                    val out = File(targetDir, "page_${(idx + 1).toString().padStart(4, '0')}.jpg")
                                    out.outputStream().buffered().use { os ->
                                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, os)
                                    }
                                } finally {
                                    if (!bmp.isRecycled) bmp.recycle()
                                }
                            }
                        }
                        count > 0
                    } finally {
                        doc.close()
                    }
                }
            }.getOrDefault(false)
        }
        if (!rendered) {
            PdfBoxInitializer.ensureInitialized(context)
            PDDocument.load(pdfFile).use { doc ->
                var pageNum = 1
                for (page in doc.pages) {
                    val res = page.resources ?: continue
                    for (name in res.xObjectNames) {
                        val xo = res.getXObject(name)
                        if (xo is PDImageXObject) {
                            val ext = xo.suffix?.ifBlank { "png" } ?: "png"
                            val out = File(targetDir, "page_${pageNum.toString().padStart(4, '0')}.$ext")
                            xo.createInputStream().use { inp -> out.outputStream().use { it.write(inp.readBytes()) } }
                            pageNum++
                        }
                    }
                }
                if (pageNum == 1) {
                    throw IOException("Could not render or extract image pages from PDF.")
                }
            }
        }
    }

    private fun ensureLocalDiskSpace(dir: File, requiredBytes: Long) {
        val available = runCatching {
            dir.mkdirs()
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        }.getOrNull() ?: return
        if (available > 0L && available < requiredBytes) {
            throw ArchiveInsufficientSpaceException(
                requiredBytes = requiredBytes,
                availableBytes = available,
                message = "Not enough space (${formatHumanBytes(available)} free, need ${formatHumanBytes(requiredBytes)})."
            )
        }
    }

    private fun formatHumanBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
