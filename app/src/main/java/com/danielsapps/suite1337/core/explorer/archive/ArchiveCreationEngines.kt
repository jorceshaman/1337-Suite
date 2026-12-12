package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.lingala.zip4j.io.outputstream.SplitOutputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal data class FlattenedSourceItem(
    val mountId: String,
    val sourcePath: String,
    val archiveEntryPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

internal suspend fun ArchiveManager.collectSourceItems(sources: List<ArchiveSourceRef>): List<FlattenedSourceItem> {
    val result = mutableListOf<FlattenedSourceItem>()
    for (source in sources) {
        coroutineContext.ensureActive()
        val fs = mountRegistry.getFileSystem(source.mountId)
            ?: throw IOException("Source storage mount unavailable: ${source.mountId}")
        val rootNode = fs.stat(source.path)
            ?: throw IOException("Source missing: ${source.path}")
        val baseName = ExplorerPathUtils.validateSingleName(rootNode.name)
        if (!rootNode.isDirectory) {
            result += FlattenedSourceItem(
                mountId = source.mountId,
                sourcePath = rootNode.path,
                archiveEntryPath = baseName,
                isDirectory = false,
                sizeBytes = rootNode.sizeBytes.coerceAtLeast(0L),
                lastModifiedMs = rootNode.lastModifiedMs
            )
        } else {
            result += FlattenedSourceItem(
                mountId = source.mountId,
                sourcePath = rootNode.path,
                archiveEntryPath = "$baseName/",
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = rootNode.lastModifiedMs
            )
            val stack = ArrayDeque<Pair<String, String>>()
            stack.addLast(rootNode.path to baseName)
            while (stack.isNotEmpty()) {
                coroutineContext.ensureActive()
                val (dirPath, relPrefix) = stack.removeLast()
                val children = fs.listDirectory(dirPath, includeHidden = true)
                for (child in children) {
                    val childRel = "$relPrefix/${child.name}"
                    if (child.isDirectory) {
                        result += FlattenedSourceItem(
                            mountId = source.mountId,
                            sourcePath = child.path,
                            archiveEntryPath = "$childRel/",
                            isDirectory = true,
                            sizeBytes = 0L,
                            lastModifiedMs = child.lastModifiedMs
                        )
                        stack.addLast(child.path to childRel)
                    } else {
                        result += FlattenedSourceItem(
                            mountId = source.mountId,
                            sourcePath = child.path,
                            archiveEntryPath = childRel,
                            isDirectory = false,
                            sizeBytes = child.sizeBytes.coerceAtLeast(0L),
                            lastModifiedMs = child.lastModifiedMs
                        )
                    }
                }
            }
        }
    }
    return result
}

internal suspend fun ArchiveManager.createZipArchive(
    stageDir: File,
    archiveName: String,
    items: List<FlattenedSourceItem>,
    level: ArchiveCompressionLevel,
    password: CharArray?,
    splitSizeBytes: Long?,
    totalBytes: Long,
    onProgress: (ArchiveProgress) -> Unit
): List<File> {
    val outFile = File(stageDir, archiveName)
    val hasPassword = password != null && password.isNotEmpty()
    val effectiveSplit = splitSizeBytes?.coerceAtLeast(65_536L)
    var bytesDone = 0L
    val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)

    val baseOut: OutputStream = if (effectiveSplit != null) {
        SplitOutputStream(outFile, effectiveSplit)
    } else {
        BufferedOutputStream(FileOutputStream(outFile), ArchiveManager.BUFFER_SIZE)
    }

    try {
        val zos = if (hasPassword) {
            ZipOutputStream(baseOut, password)
        } else {
            ZipOutputStream(baseOut)
        }
        zos.use { zipOut ->
            items.forEachIndexed { idx, item ->
                coroutineContext.ensureActive()
                val params = ZipParameters().apply {
                    fileNameInZip = item.archiveEntryPath
                    compressionMethod = if (item.isDirectory || (level == ArchiveCompressionLevel.STORE && item.sizeBytes >= 0L)) {
                        CompressionMethod.STORE
                    } else {
                        CompressionMethod.DEFLATE
                    }
                    if (!item.isDirectory && item.sizeBytes >= 0L) {
                        entrySize = item.sizeBytes
                    }
                    compressionLevel = when (level) {
                        ArchiveCompressionLevel.STORE -> CompressionLevel.FASTEST
                        ArchiveCompressionLevel.FAST -> CompressionLevel.FAST
                        ArchiveCompressionLevel.NORMAL -> CompressionLevel.NORMAL
                        ArchiveCompressionLevel.MAXIMUM -> CompressionLevel.MAXIMUM
                    }
                    if (item.lastModifiedMs > 0L) {
                        lastModifiedFileTime = item.lastModifiedMs
                    }
                    if (!item.isDirectory && hasPassword) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        aesVersion = AesVersion.TWO
                    }
                }
                zipOut.putNextEntry(params)
                if (!item.isDirectory) {
                    val fs = mountRegistry.getFileSystem(item.mountId)
                        ?: throw IOException("Source mount missing: ${item.mountId}")
                    fs.openInputStream(item.sourcePath).use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val r = input.read(buffer)
                            if (r < 0) break
                            if (r > 0) {
                                zipOut.write(buffer, 0, r)
                                bytesDone += r
                                onProgress(
                                    ArchiveProgress(
                                        operationTitle = "Compressing $archiveName",
                                        currentEntryName = item.archiveEntryPath,
                                        processedEntries = idx,
                                        totalEntries = items.size,
                                        bytesProcessed = bytesDone,
                                        totalBytesEstimated = totalBytes
                                    )
                                )
                            }
                        }
                    }
                }
                zipOut.closeEntry()
            }
        }
    } catch (t: Throwable) {
        runCatching { baseOut.close() }
        throw t
    }

    val files = stageDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase(Locale.US) }.orEmpty()
    if (files.isEmpty()) throw IOException("No ZIP output file produced.")
    return files
}

internal suspend fun ArchiveManager.createSevenZArchive(
    stageDir: File,
    archiveName: String,
    items: List<FlattenedSourceItem>,
    level: ArchiveCompressionLevel,
    password: CharArray?,
    splitSizeBytes: Long?,
    totalBytes: Long,
    onProgress: (ArchiveProgress) -> Unit
): List<File> {
    if (SevenZipNativeBridge.isAvailable()) {
        val nativeEntries = items.map { item ->
            SevenZipNativeEngine.SevenZipCreateEntry(
                archiveEntryPath = item.archiveEntryPath,
                isDirectory = item.isDirectory,
                sizeBytes = item.sizeBytes,
                lastModifiedMs = item.lastModifiedMs,
                openInputStream = {
                    runBlocking(Dispatchers.IO) {
                        val fs = mountRegistry.getFileSystem(item.mountId)
                            ?: throw IOException("Source mount missing: ${item.mountId}")
                        fs.openInputStream(item.sourcePath)
                    }
                }
            )
        }
        val nativeResult = runCatching {
            SevenZipNativeEngine.createSevenZNative(
                stageDir = stageDir,
                archiveName = archiveName,
                items = nativeEntries,
                level = level,
                password = password,
                splitSizeBytes = splitSizeBytes,
                totalBytes = totalBytes,
                onProgress = onProgress
            )
        }
        if (nativeResult.isSuccess) return nativeResult.getOrThrow()
        stageDir.listFiles()?.forEach { runCatching { it.delete() } }
    }
    val hasPassword = password != null && password.isNotEmpty()
    var splitChannel: MultiVolumeWritableSeekableByteChannel? = null
    val singleOutFile = File(stageDir, archiveName)

    val sevenZOut = if (splitSizeBytes != null) {
        val baseName = if (archiveName.lowercase(Locale.US).endsWith(".7z")) archiveName else "$archiveName.7z"
        splitChannel = MultiVolumeWritableSeekableByteChannel(splitSizeBytes.coerceAtLeast(65_536L)) { partIdx ->
            File(stageDir, "$baseName.${String.format(Locale.US, "%03d", partIdx)}")
        }
        if (hasPassword) SevenZOutputFile(splitChannel, password) else SevenZOutputFile(splitChannel)
    } else {
        if (hasPassword) SevenZOutputFile(singleOutFile, password) else SevenZOutputFile(singleOutFile)
    }

    var bytesDone = 0L
    val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)

    sevenZOut.use { out ->
        out.setContentCompression(if (level == ArchiveCompressionLevel.STORE) SevenZMethod.COPY else SevenZMethod.LZMA2)
        items.forEachIndexed { idx, item ->
            coroutineContext.ensureActive()
            val entry = SevenZArchiveEntry().apply {
                name = item.archiveEntryPath.trimEnd('/')
                isDirectory = item.isDirectory
                size = if (item.isDirectory) 0L else item.sizeBytes
                if (item.lastModifiedMs > 0L) setLastModifiedDate(Date(item.lastModifiedMs))
            }
            out.putArchiveEntry(entry)
            if (!item.isDirectory) {
                val fs = mountRegistry.getFileSystem(item.mountId)
                    ?: throw IOException("Source mount missing: ${item.mountId}")
                fs.openInputStream(item.sourcePath).use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val r = input.read(buffer)
                        if (r < 0) break
                        if (r > 0) {
                            out.write(buffer, 0, r)
                            bytesDone += r
                            onProgress(
                                ArchiveProgress(
                                    operationTitle = "Compressing $archiveName",
                                    currentEntryName = item.archiveEntryPath,
                                    processedEntries = idx,
                                    totalEntries = items.size,
                                    bytesProcessed = bytesDone,
                                    totalBytesEstimated = totalBytes
                                )
                            )
                        }
                    }
                }
            }
            out.closeArchiveEntry()
        }
        out.finish()
    }

    return splitChannel?.createdFiles() ?: listOf(singleOutFile)
}

internal suspend fun ArchiveManager.createTarArchive(
    stageDir: File,
    archiveName: String,
    format: ArchiveFormat,
    items: List<FlattenedSourceItem>,
    level: ArchiveCompressionLevel,
    totalBytes: Long,
    onProgress: (ArchiveProgress) -> Unit
): List<File> {
    val outFile = File(stageDir, archiveName)
    var bytesDone = 0L
    val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)

    FileOutputStream(outFile).use { fos ->
        BufferedOutputStream(fos, ArchiveManager.BUFFER_SIZE).use { bos ->
            val compressorOut: OutputStream = when (format) {
                ArchiveFormat.TAR -> bos
                ArchiveFormat.TAR_GZ -> {
                    val gp = GzipParameters().apply { compressionLevel = level.zipLevel.coerceIn(1, 9) }
                    GzipCompressorOutputStream(bos, gp)
                }
                ArchiveFormat.TAR_BZ2 -> BZip2CompressorOutputStream(bos)
                ArchiveFormat.TAR_XZ -> XZCompressorOutputStream(bos, level.xzPreset)
                ArchiveFormat.TAR_ZST -> {
                    ZstdNativeBridge.ensureLoaded()
                    ZstdOutputStream(bos, level.zstdLevel)
                }
                else -> bos
            }

            TarArchiveOutputStream(compressorOut).use { tarOut ->
                tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tarOut.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)

                items.forEachIndexed { idx, item ->
                    coroutineContext.ensureActive()
                    val entry = TarArchiveEntry(item.archiveEntryPath).apply {
                        if (!item.isDirectory) size = item.sizeBytes
                        if (item.lastModifiedMs > 0L) setModTime(item.lastModifiedMs)
                    }
                    tarOut.putArchiveEntry(entry)
                    if (!item.isDirectory) {
                        val fs = mountRegistry.getFileSystem(item.mountId)
                            ?: throw IOException("Source mount missing: ${item.mountId}")
                        fs.openInputStream(item.sourcePath).use { input ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val r = input.read(buffer)
                                if (r < 0) break
                                if (r > 0) {
                                    tarOut.write(buffer, 0, r)
                                    bytesDone += r
                                    onProgress(
                                        ArchiveProgress(
                                            operationTitle = "Compressing $archiveName",
                                            currentEntryName = item.archiveEntryPath,
                                            processedEntries = idx,
                                            totalEntries = items.size,
                                            bytesProcessed = bytesDone,
                                            totalBytesEstimated = totalBytes
                                        )
                                    )
                                }
                            }
                        }
                    }
                    tarOut.closeArchiveEntry()
                }
                tarOut.finish()
            }
        }
    }
    return listOf(outFile)
}

internal suspend fun ArchiveManager.createSingleCompressorArchive(
    stageDir: File,
    archiveName: String,
    format: ArchiveFormat,
    item: FlattenedSourceItem,
    level: ArchiveCompressionLevel,
    onProgress: (ArchiveProgress) -> Unit
): List<File> {
    val outFile = File(stageDir, archiveName)
    val fs = mountRegistry.getFileSystem(item.mountId)
        ?: throw IOException("Source mount missing: ${item.mountId}")
    var bytesDone = 0L
    val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)

    FileOutputStream(outFile).use { fos ->
        BufferedOutputStream(fos, ArchiveManager.BUFFER_SIZE).use { bos ->
            val compressorOut: OutputStream = when (format) {
                ArchiveFormat.GZ -> {
                    val gp = GzipParameters().apply { compressionLevel = level.zipLevel.coerceIn(1, 9) }
                    GzipCompressorOutputStream(bos, gp)
                }
                ArchiveFormat.BZ2 -> BZip2CompressorOutputStream(bos)
                ArchiveFormat.XZ -> XZCompressorOutputStream(bos, level.xzPreset)
                ArchiveFormat.ZSTD -> {
                    ZstdNativeBridge.ensureLoaded()
                    ZstdOutputStream(bos, level.zstdLevel)
                }
                else -> throw IllegalArgumentException("Unsupported single-file compressor: $format")
            }
            compressorOut.use { out ->
                fs.openInputStream(item.sourcePath).use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val r = input.read(buffer)
                        if (r < 0) break
                        if (r > 0) {
                            out.write(buffer, 0, r)
                            bytesDone += r
                            onProgress(
                                ArchiveProgress(
                                    operationTitle = "Compressing $archiveName",
                                    currentEntryName = item.archiveEntryPath,
                                    processedEntries = 0,
                                    totalEntries = 1,
                                    bytesProcessed = bytesDone,
                                    totalBytesEstimated = item.sizeBytes
                                )
                            )
                        }
                    }
                }
            }
        }
    }
    return listOf(outFile)
}

internal suspend fun ArchiveManager.commitNonLocalTempArchive(
    targetFs: ExplorerFileSystem,
    tempPath: String,
    destPath: String,
    destName: String,
    parentDir: String
) {
    val existing = runCatching { targetFs.stat(destPath) }.getOrNull()
    if (existing == null || existing.isDirectory) {
        targetFs.rename(tempPath, destName)
        return
    }
    val backupName = ".bak_${UUID.randomUUID().toString().take(8)}_$destName"
    val backupPath = ExplorerPathUtils.joinPath(parentDir, backupName)
    val backedUp = runCatching {
        targetFs.rename(destPath, backupName)
        true
    }.getOrDefault(false)
    if (backedUp) {
        try {
            targetFs.rename(tempPath, destName)
            withContext(NonCancellable) {
                runCatching { targetFs.delete(backupPath, recursive = false) }
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { targetFs.rename(backupPath, destName) }
            }
            throw t
        }
        return
    }
    val directMoved = runCatching {
        targetFs.rename(tempPath, destName)
        true
    }.getOrDefault(false)
    if (!directMoved) {
        targetFs.delete(destPath, recursive = false)
        targetFs.rename(tempPath, destName)
    }
}
