package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal suspend fun ArchiveManager.resolveArchiveVolumes(
    mountId: String,
    archivePath: String,
    archiveName: String,
    format: ArchiveFormat
): ResolvedArchiveVolumes {
    val fs = mountRegistry.getFileSystem(mountId)
        ?: throw IOException("Storage mount is unavailable: $mountId")
    val normPath = ExplorerPathUtils.normalizePath(archivePath)
    val primaryStat = fs.stat(normPath)
        ?: throw IOException("Archive not found: $archivePath")

    val parentPath = ExplorerPathUtils.parentPath(normPath, fs.rootPath)
    val orderedRefs: List<ArchiveVolumeRef> = if (format.supportsSplitVolumes || normPath.matches(Regex(".*\\.\\d{3,}$"))) {
        val siblings = if (parentPath != null) {
            runCatching { fs.listDirectory(parentPath, includeHidden = true) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val siblingByName = siblings.associateBy { it.name }
        val discoveredNames = ArchiveFormatDetector.discoverSplitVolumeNames(
            siblingNames = siblings.map { it.name },
            selectedName = archiveName,
            format = format
        )
        discoveredNames.mapNotNull { n ->
            siblingByName[n]?.let { node ->
                ArchiveVolumeRef(node.path, node.name, node.sizeBytes, node.lastModifiedMs)
            }
        }.ifEmpty {
            listOf(ArchiveVolumeRef(normPath, archiveName, primaryStat.sizeBytes, primaryStat.lastModifiedMs))
        }
    } else {
        listOf(ArchiveVolumeRef(normPath, archiveName, primaryStat.sizeBytes, primaryStat.lastModifiedMs))
    }

    val primaryName = ArchiveFormatDetector.resolvePrimaryVolumeName(
        siblingNames = orderedRefs.map { it.name },
        selectedName = archiveName,
        format = format
    )
    val primaryIndex = orderedRefs.indexOfFirst { it.name == primaryName }.coerceAtLeast(0)

    val localFiles = if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
        orderedRefs.map { File(ExplorerPathUtils.normalizePath(it.path)) }
    } else {
        null
    }

    return ResolvedArchiveVolumes(
        fs = fs,
        primaryIndex = primaryIndex,
        orderedVolumes = orderedRefs,
        primaryLocalFileOrNull = localFiles?.getOrNull(primaryIndex),
        orderedLocalFilesOrNull = localFiles
    )
}

internal suspend fun ArchiveManager.openZip4jFile(
    resolved: ResolvedArchiveVolumes,
    password: CharArray?
): CloseableZipHandle {
    val stagedPair = if (resolved.primaryLocalFileOrNull == null) stageVolumesLocallyForRandomFile(resolved) else null
    val targetFile = resolved.primaryLocalFileOrNull ?: stagedPair!!.first
    val stagedDir = stagedPair?.second
    return try {
        val zip = if (password != null && password.isNotEmpty()) ZipFile(targetFile, password) else ZipFile(targetFile)
        CloseableZipHandle(zip, stagedDir)
    } catch (t: Throwable) {
        runCatching { stagedDir?.deleteRecursively() }
        throw t
    }
}

internal suspend fun ArchiveManager.stageVolumesLocallyForRandomFile(resolved: ResolvedArchiveVolumes): Pair<File, File> {
    val totalRemoteBytes = resolved.orderedVolumes.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val usableBytes = stagingRootDir.usableSpace
    if (totalRemoteBytes > ArchiveManager.MAX_REMOTE_ZIP_STAGE_BYTES) {
        throw IOException("Remote archive exceeds 512 MiB local staging cap ($totalRemoteBytes bytes).")
    }
    if (usableBytes > 0L && totalRemoteBytes > usableBytes / 2L) {
        throw IOException("Insufficient local cache space to stage remote archive ($totalRemoteBytes bytes).")
    }
    val key = "${resolved.fs.mountId}:${resolved.primaryRef.path}".hashCode().toUInt().toString(16)
    val cacheDir = File(stagingRootDir, "zip_open_${key}_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
    val stagedFiles = mutableListOf<File>()
    try {
        var copiedBytes = 0L
        for (vol in resolved.orderedVolumes) {
            coroutineContext.ensureActive()
            val outFile = File(cacheDir, ExplorerPathUtils.validateSingleName(vol.name))
            resolved.fs.openInputStream(vol.path).use { input ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        copiedBytes += read
                        if (copiedBytes > ArchiveManager.MAX_REMOTE_ZIP_STAGE_BYTES) {
                            throw IOException("Remote archive stream exceeded 512 MiB staging ceiling.")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (vol.lastModifiedMs > 0L) outFile.setLastModified(vol.lastModifiedMs)
            stagedFiles += outFile
        }
        return stagedFiles[resolved.primaryIndex] to cacheDir
    } catch (t: Throwable) {
        runCatching { cacheDir.deleteRecursively() }
        throw t
    }
}

internal suspend fun ArchiveManager.openSevenZFile(
    resolved: ResolvedArchiveVolumes,
    password: CharArray?
): SevenZFile {
    val channels = ArrayList<SeekableByteChannel>(resolved.orderedVolumes.size)
    try {
        val localFiles = resolved.orderedLocalFilesOrNull
        if (localFiles != null) {
            localFiles.forEach { file -> channels += FileChannel.open(file.toPath(), StandardOpenOption.READ) }
        } else {
            for (vol in resolved.orderedVolumes) {
                val ch = runCatching {
                    ExplorerRandomAccessSeekableChannel(resolved.fs.openRandomAccess(vol.path))
                }.getOrElse {
                    FileChannel.open(stageSingleVolume(resolved.fs, vol).toPath(), StandardOpenOption.READ)
                }
                channels += ch
            }
        }
        val combined: SeekableByteChannel = if (channels.size == 1) channels[0] else MultiReadOnlySeekableByteChannel(channels)
        return try {
            val builder = SevenZFile.builder().setSeekableByteChannel(combined)
            if (password != null && password.isNotEmpty()) builder.setPassword(password)
            builder.get()
        } catch (e: PasswordRequiredException) {
            runCatching { combined.close() }
            throw ArchivePasswordRequiredException(
                e.message ?: "Password required for encrypted 7z archive.",
                wrongPassword = password != null && password.isNotEmpty()
            )
        } catch (io: IOException) {
            runCatching { combined.close() }
            throw mapSevenZException(io, password)
        }
    } catch (t: Throwable) {
        channels.forEach { runCatching { it.close() } }
        throw t
    }
}

internal suspend fun ArchiveManager.stageSingleVolume(fs: ExplorerFileSystem, vol: ArchiveVolumeRef): File {
    val key = "${fs.mountId}:${vol.path}".hashCode().toUInt().toString(16)
    val outFile = File(stagingRootDir, "${key}_${ExplorerPathUtils.validateSingleName(vol.name)}")
    if (!(outFile.exists() && outFile.length() == vol.sizeBytes)) {
        fs.openInputStream(vol.path).use { input ->
            FileOutputStream(outFile).use { output -> input.copyTo(output, ArchiveManager.BUFFER_SIZE) }
        }
    }
    return outFile
}

internal suspend fun ArchiveManager.ensureLocalFilesForNative(resolved: ResolvedArchiveVolumes): LocalNativeFilesHandle {
    resolved.orderedLocalFilesOrNull?.let { return LocalNativeFilesHandle(it, null) }
    val (_, stagedDir) = stageVolumesLocallyForRandomFile(resolved)
    val orderedStaged = resolved.orderedVolumes.map { File(stagedDir, ExplorerPathUtils.validateSingleName(it.name)) }
    return LocalNativeFilesHandle(orderedStaged, stagedDir)
}

internal suspend fun ArchiveManager.openVolumeSequenceStream(resolved: ResolvedArchiveVolumes): InputStream {
    val localFiles = resolved.orderedLocalFilesOrNull
    return if (localFiles != null) {
        if (localFiles.size == 1) {
            val raw = FileInputStream(localFiles[0])
            try {
                BufferedInputStream(raw, ArchiveManager.BUFFER_SIZE)
            } catch (t: Throwable) {
                runCatching { raw.close() }
                throw t
            }
        } else {
            SequenceInputStream(ArchiveManager.LazyVolumeStreamEnumeration(localFiles.size) { FileInputStream(localFiles[it]) })
        }
    } else if (resolved.orderedVolumes.size == 1) {
        val raw = resolved.fs.openInputStream(resolved.orderedVolumes[0].path)
        try {
            BufferedInputStream(raw, ArchiveManager.BUFFER_SIZE)
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
    } else {
        SequenceInputStream(
            ArchiveManager.LazyVolumeStreamEnumeration(resolved.orderedVolumes.size) { idx ->
                runBlocking(Dispatchers.IO) { resolved.fs.openInputStream(resolved.orderedVolumes[idx].path) }
            }
        )
    }
}

internal fun ArchiveManager.openDecompressorStream(raw: InputStream, format: ArchiveFormat): InputStream {
    val buffered = try {
        BufferedInputStream(raw, ArchiveManager.BUFFER_SIZE)
    } catch (t: Throwable) {
        runCatching { raw.close() }
        throw t
    }
    return try {
        when (format) {
            ArchiveFormat.TAR -> buffered
            ArchiveFormat.GZ, ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(buffered)
            ArchiveFormat.BZ2, ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(buffered)
            ArchiveFormat.XZ, ArchiveFormat.TAR_XZ -> XZCompressorInputStream(buffered)
            ArchiveFormat.ZSTD, ArchiveFormat.TAR_ZST -> {
                ZstdNativeBridge.ensureLoaded()
                ZstdInputStream(buffered)
            }
            else -> buffered
        }
    } catch (t: Throwable) {
        runCatching { buffered.close() }
        runCatching { raw.close() }
        throw t
    }
}

internal suspend fun ArchiveManager.openTarInputStream(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat
): TarArchiveInputStream {
    val raw = openVolumeSequenceStream(resolved)
    val decompressed = try {
        openDecompressorStream(raw, format)
    } catch (t: Throwable) {
        runCatching { raw.close() }
        throw t
    }
    return try {
        TarArchiveInputStream(decompressed)
    } catch (t: Throwable) {
        runCatching { decompressed.close() }
        runCatching { raw.close() }
        throw t
    }
}

internal suspend fun ArchiveManager.listNativeContainerEntries(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat,
    password: CharArray?
): List<ArchiveEntryInfo> {
    val localHandle = ensureLocalFilesForNative(resolved)
    try {
        if (SevenZipNativeBridge.isAvailable()) {
            try {
                return SevenZipNativeEngine.listEntries(localHandle.files, format, password)
            } catch (auth: ArchivePasswordRequiredException) {
                throw auth
            } catch (_: Throwable) {
                // Try libarchive next
            }
        }
        if (LibarchiveNativeBridge.isAvailable()) {
            return LibarchiveNativeBridge.listEntries(localHandle.files, password)
        }
        throw IOException("No native container engine available for ${format.label}.")
    } finally {
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
    }
}

internal suspend fun ArchiveManager.openNativeContainerEntryStream(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat,
    cleanEntry: String,
    password: CharArray?
): InputStream {
    val localHandle = ensureLocalFilesForNative(resolved)
    val tmpFile = File(stagingRootDir, "nat_entry_${UUID.randomUUID().toString().take(8)}.bin")
    try {
        if (SevenZipNativeBridge.isAvailable()) {
            try {
                SevenZipNativeEngine.extractEntryToFile(localHandle.files, format, cleanEntry, password, tmpFile)
                return TempFileDeletingInputStream(FileInputStream(tmpFile), tmpFile, localHandle.stagedDirToDelete)
            } catch (auth: ArchivePasswordRequiredException) {
                throw auth
            } catch (sec: ZipSlipSecurityException) {
                throw sec
            } catch (_: Throwable) {
                runCatching { tmpFile.delete() }
            }
        }
        if (LibarchiveNativeBridge.isAvailable()) {
            LibarchiveNativeBridge.extractEntryToTempFile(localHandle.files, cleanEntry, password, tmpFile)
            return TempFileDeletingInputStream(FileInputStream(tmpFile), tmpFile, localHandle.stagedDirToDelete)
        }
        throw IOException("No native container engine available for ${format.label}.")
    } catch (t: Throwable) {
        runCatching { tmpFile.delete() }
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
        throw t
    }
}

internal suspend fun ArchiveManager.extractNativeContainer(
    resolvedVolumes: ResolvedArchiveVolumes,
    format: ArchiveFormat,
    pwd: CharArray?,
    onEntry: suspend (
        rawEntryName: String,
        isDirectory: Boolean,
        lastModifiedMs: Long,
        stream: InputStream?,
        totalEntriesHint: Int,
        totalBytesHint: Long
    ) -> Unit
) {
    val localHandle = ensureLocalFilesForNative(resolvedVolumes)
    try {
        if (SevenZipNativeBridge.isAvailable()) {
            try {
                SevenZipNativeEngine.extractAll(localHandle.files, format, pwd) { rawName, isDir, modMs, stream, totalEntries, totalBytes ->
                    runBlocking { onEntry(rawName, isDir, modMs, stream, totalEntries, totalBytes) }
                }
                return
            } catch (auth: ArchivePasswordRequiredException) {
                throw auth
            } catch (sec: ZipSlipSecurityException) {
                throw sec
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Try libarchive fallback below
            }
        }
        if (LibarchiveNativeBridge.isAvailable()) {
            LibarchiveNativeBridge.extractAll(localHandle.files, pwd) { rawName, isDir, modMs, stream ->
                runBlocking {
                    if (stream != null) stream.use { onEntry(rawName, isDir, modMs, it, 1, 0L) }
                    else onEntry(rawName, isDir, modMs, null, 1, 0L)
                }
            }
            return
        }
        throw IOException("No native extraction engine available for ${format.label}.")
    } finally {
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
    }
}

internal suspend fun ArchiveManager.estimateExtractionBytes(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat,
    filterPaths: Set<String>?,
    password: CharArray?
): Long {
    return when (format) {
        ArchiveFormat.ZIP -> {
            openZip4jFile(resolved, password).use { zipHandle ->
                val headers = try {
                    zipHandle.zipFile.fileHeaders
                } catch (ze: ZipException) {
                    throw mapZipException(ze)
                }
                headers.sumOf { h ->
                    val norm = ArchiveSecurityValidator.sanitizeEntryPathOrNull(h.fileName)
                    if (norm != null && matchesSelectionFilter(norm, h.isDirectory, filterPaths)) h.uncompressedSize.coerceAtLeast(0L) else 0L
                }
            }
        }
        ArchiveFormat.SEVEN_Z -> {
            openSevenZFile(resolved, password).use { sevenZ ->
                sevenZ.entries.sumOf { e ->
                    val norm = ArchiveSecurityValidator.sanitizeEntryPathOrNull(e.name)
                    if (norm != null && matchesSelectionFilter(norm, e.isDirectory, filterPaths)) e.size.coerceAtLeast(0L) else 0L
                }
            }
        }
        ArchiveFormat.RAR -> {
            if (!LibarchiveNativeBridge.isAvailable()) {
                throw IOException("BSD libarchive engine is unavailable on this runtime.")
            }
            val localHandle = ensureLocalFilesForNative(resolved)
            try {
                LibarchiveNativeBridge.listEntries(localHandle.files, password).sumOf { e ->
                    if (matchesSelectionFilter(e.entryPath, e.isDirectory, filterPaths)) e.uncompressedSizeBytes.coerceAtLeast(0L) else 0L
                }
            } finally {
                runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
            }
        }
        ArchiveFormat.ISO,
        ArchiveFormat.CAB -> {
            val localHandle = ensureLocalFilesForNative(resolved)
            try {
                val list = if (SevenZipNativeBridge.isAvailable()) {
                    SevenZipNativeEngine.listEntries(localHandle.files, format, password)
                } else if (LibarchiveNativeBridge.isAvailable()) {
                    LibarchiveNativeBridge.listEntries(localHandle.files, password)
                } else {
                    emptyList()
                }
                list.sumOf { e ->
                    if (matchesSelectionFilter(e.entryPath, e.isDirectory, filterPaths)) e.uncompressedSizeBytes.coerceAtLeast(0L) else 0L
                }
            } finally {
                runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
            }
        }
        else -> resolved.orderedVolumes.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
}

internal fun matchesSelectionFilter(
    normalizedPath: String,
    isDirectory: Boolean,
    filterPaths: Set<String>?
): Boolean {
    if (filterPaths.isNullOrEmpty()) return true
    if (normalizedPath in filterPaths) return true
    return filterPaths.any { selected ->
        normalizedPath.startsWith("$selected/") ||
            (isDirectory && selected.startsWith("$normalizedPath/"))
    }
}

internal suspend fun ensureTargetDirectoryTree(
    targetFs: ExplorerFileSystem,
    rootPath: String,
    segments: List<String>
): String {
    val normRoot = ExplorerPathUtils.normalizePath(rootPath)
    var cursor = normRoot
    val accumulated = ArrayList<String>(segments.size)
    for (segment in segments) {
        val clean = ExplorerPathUtils.validateSingleName(segment)
        accumulated += clean
        val nextPath = if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            ExplorerPathUtils.normalizePath(
                ArchiveSecurityValidator.resolveSafeLocalTarget(File(normRoot), accumulated.joinToString("/")).absolutePath
            )
        } else {
            ArchiveSecurityValidator.resolveSafeTargetPath(normRoot, accumulated.joinToString("/")).second
        }
        val existing = targetFs.stat(nextPath)
        cursor = when {
            existing == null -> targetFs.createDirectory(cursor, clean).path
            existing.isDirectory -> existing.path
            else -> throw IOException("Cannot create folder '$clean': a file with that name already exists.")
        }
    }
    return cursor
}

internal suspend fun resolveDestinationFileName(
    targetFs: ExplorerFileSystem,
    targetDirPath: String,
    desiredName: String,
    conflictPolicy: ArchiveConflictPolicy
): String? {
    val existing = targetFs.stat(ExplorerPathUtils.joinPath(targetDirPath, desiredName)) ?: return desiredName
    if (existing.isDirectory) {
        return if (conflictPolicy == ArchiveConflictPolicy.KEEP_BOTH) {
            ExplorerTransferQueueManager.resolveUniqueSiblingName(targetFs, targetDirPath, desiredName, isDirectory = false)
        } else null
    }
    return when (conflictPolicy) {
        ArchiveConflictPolicy.OVERWRITE -> desiredName
        ArchiveConflictPolicy.SKIP -> null
        ArchiveConflictPolicy.KEEP_BOTH ->
            ExplorerTransferQueueManager.resolveUniqueSiblingName(targetFs, targetDirPath, desiredName, isDirectory = false)
    }
}

internal fun resolveFormatOrThrow(fileName: String): ArchiveFormat {
    ArchiveFormatDetector.detectFormat(fileName)?.let { return it }
    if (fileName.lowercase(Locale.US).endsWith(".apk")) return ArchiveFormat.ZIP
    throw IOException("Unsupported archive format: $fileName")
}

internal fun isSevenZEntryEncrypted(entry: SevenZArchiveEntry): Boolean =
    entry.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true

internal fun mapZipException(ze: ZipException): Throwable {
    val msg = ze.message.orEmpty()
    return when {
        ze.type == ZipException.Type.WRONG_PASSWORD ||
            msg.contains("wrong password", ignoreCase = true) ->
            ArchivePasswordRequiredException("Incorrect ZIP archive password.", wrongPassword = true)
        msg.contains("password", ignoreCase = true) ||
            msg.contains("encrypted", ignoreCase = true) ->
            ArchivePasswordRequiredException("Password required for encrypted ZIP entry.", wrongPassword = false)
        else -> ze
    }
}

internal fun mapSevenZException(io: IOException, hasNonEmptyPassword: Boolean): Throwable {
    val msg = io.message.orEmpty()
    return if (
        io is PasswordRequiredException ||
        msg.contains("password", ignoreCase = true) ||
        msg.contains("cannot read encrypted", ignoreCase = true) ||
        (hasNonEmptyPassword && (msg.contains("corrupt", ignoreCase = true) ||
            msg.contains("crc", ignoreCase = true) ||
            msg.contains("checksum", ignoreCase = true) ||
            msg.contains("padding", ignoreCase = true)))
    ) {
        ArchivePasswordRequiredException(
            if (hasNonEmptyPassword) "Incorrect 7z archive password." else "Password required for encrypted 7z archive.",
            wrongPassword = hasNonEmptyPassword
        )
    } else {
        io
    }
}

internal fun mapSevenZException(io: IOException, password: CharArray?): Throwable =
    mapSevenZException(io, password != null && password.isNotEmpty())
