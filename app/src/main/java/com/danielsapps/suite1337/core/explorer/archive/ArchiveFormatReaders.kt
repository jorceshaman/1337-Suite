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
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal data class ArchiveVolumeRef(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

internal data class ResolvedArchiveVolumes(
    val fs: ExplorerFileSystem,
    val primaryIndex: Int,
    val orderedVolumes: List<ArchiveVolumeRef>,
    val primaryLocalFileOrNull: File?,
    val orderedLocalFilesOrNull: List<File>?
) {
    val primaryRef: ArchiveVolumeRef get() = orderedVolumes[primaryIndex]
    val primarySizeBytes: Long get() = primaryRef.sizeBytes
    val primaryLastModifiedMs: Long get() = primaryRef.lastModifiedMs
}

internal class CloseableZipHandle(
    val zipFile: ZipFile,
    private val stagedDirToDelete: File?
) : Closeable {
    override fun close() {
        try {
            runCatching { zipFile.close() }
        } finally {
            runCatching { stagedDirToDelete?.deleteRecursively() }
        }
    }
}

internal data class LocalNativeFilesHandle(
    val files: List<File>,
    val stagedDirToDelete: File?
)

internal class TempFileDeletingInputStream(
    inner: InputStream,
    private val tempFile: File,
    private val stagedDir: File?
) : FilterInputStream(inner) {
    override fun close() {
        try {
            super.close()
        } finally {
            runCatching { tempFile.delete() }
            runCatching { stagedDir?.deleteRecursively() }
        }
    }
}

internal class SevenZCurrentEntryInputStream(
    private val sevenZ: SevenZFile,
    private val hasNonEmptyPassword: Boolean = false
) : InputStream() {
    override fun read(): Int = try {
        sevenZ.read()
    } catch (io: IOException) {
        throw mapSevenZException(io, hasNonEmptyPassword)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = try {
        sevenZ.read(b, off, len)
    } catch (io: IOException) {
        throw mapSevenZException(io, hasNonEmptyPassword)
    }

    override fun close() {
        // Closed by caller / owning SevenZFile wrapper
    }
}

// ---- Listing & Single-Entry Streaming ----

internal suspend fun ArchiveManager.listZipEntries(
    resolved: ResolvedArchiveVolumes,
    password: CharArray?
): List<ArchiveEntryInfo> {
    return openZip4jFile(resolved, password).use { zipHandle ->
        val headers = try {
            zipHandle.zipFile.fileHeaders
        } catch (ze: ZipException) {
            throw mapZipException(ze)
        }
        headers.mapNotNull { header ->
            if (ArchiveManager.isZipSymbolicLink(header.externalFileAttributes)) return@mapNotNull null
            val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(header.fileName) ?: return@mapNotNull null
            ArchiveEntryInfo(
                entryPath = sanitized,
                name = sanitized.substringAfterLast('/'),
                isDirectory = header.isDirectory,
                uncompressedSizeBytes = if (header.isDirectory) 0L else header.uncompressedSize.coerceAtLeast(0L),
                compressedSizeBytes = header.compressedSize.coerceAtLeast(0L),
                lastModifiedMs = header.lastModifiedTimeEpoch.coerceAtLeast(0L),
                isEncrypted = header.isEncrypted,
                crc32 = header.crc
            )
        }
    }
}

internal suspend fun ArchiveManager.openZipEntryStream(
    resolved: ResolvedArchiveVolumes,
    cleanEntry: String,
    password: CharArray?
): InputStream {
    val zipHandle = openZip4jFile(resolved, password)
    val zipFile = zipHandle.zipFile
    try {
        val header = zipFile.fileHeaders.firstOrNull {
            ArchiveSecurityValidator.sanitizeEntryPathOrNull(it.fileName) == cleanEntry
        } ?: throw IOException("Archive entry not found: $cleanEntry")
        if (header.isDirectory) throw IOException("Cannot open directory entry as stream: $cleanEntry")
        if (header.isEncrypted && (password == null || password.isEmpty())) {
            throw ArchivePasswordRequiredException("Password required to read $cleanEntry")
        }
        val stream = try {
            zipFile.getInputStream(header)
        } catch (ze: ZipException) {
            throw mapZipException(ze)
        }
        return object : FilterInputStream(stream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { zipHandle.close() }
                }
            }
        }
    } catch (t: Throwable) {
        runCatching { zipHandle.close() }
        throw t
    }
}

internal suspend fun ArchiveManager.listSevenZEntries(
    resolved: ResolvedArchiveVolumes,
    password: CharArray?
): List<ArchiveEntryInfo> {
    if (SevenZipNativeBridge.isAvailable()) {
        val localHandle = ensureLocalFilesForNative(resolved)
        try {
            return SevenZipNativeEngine.listEntries(localHandle.files, ArchiveFormat.SEVEN_Z, password)
        } catch (auth: ArchivePasswordRequiredException) {
            throw auth
        } catch (_: UnsatisfiedLinkError) {
            // Fall back to Commons Compress / libarchive below
        } catch (_: Throwable) {
            if (LibarchiveNativeBridge.isAvailable()) {
                return LibarchiveNativeBridge.listEntries(localHandle.files, password)
            }
        } finally {
            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
        }
    }
    if (LibarchiveNativeBridge.isAvailable()) {
        val localHandle = ensureLocalFilesForNative(resolved)
        try {
            return LibarchiveNativeBridge.listEntries(localHandle.files, password)
        } catch (auth: ArchivePasswordRequiredException) {
            throw auth
        } catch (_: Throwable) {
            // Fall back to Commons Compress below
        } finally {
            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
        }
    }
    openSevenZFile(resolved, password).use { sevenZ ->
        val rawEntries = sevenZ.entries.toList()
        var detectedStreamEncryption = false
        val firstNonEmptyFileIdx = rawEntries.indexOfFirst { !it.isDirectory && it.size > 0L }
        if (firstNonEmptyFileIdx >= 0) {
            try {
                for (i in 0..firstNonEmptyFileIdx) {
                    val probed = sevenZ.nextEntry ?: break
                    if (isSevenZEntryEncrypted(probed)) detectedStreamEncryption = true
                }
            } catch (_: PasswordRequiredException) {
                detectedStreamEncryption = true
            } catch (_: IOException) {
                // Preserve header metadata if cipher setup fails without a password.
            }
        }
        return rawEntries.mapNotNull { entry ->
            val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(entry.name) ?: return@mapNotNull null
            val modMs = runCatching { entry.lastModifiedDate?.time ?: 0L }.getOrDefault(0L)
            val encrypted = isSevenZEntryEncrypted(entry) || (!entry.isDirectory && detectedStreamEncryption)
            ArchiveEntryInfo(
                entryPath = sanitized,
                name = sanitized.substringAfterLast('/'),
                isDirectory = entry.isDirectory,
                uncompressedSizeBytes = if (entry.isDirectory) 0L else entry.size.coerceAtLeast(0L),
                compressedSizeBytes = -1L,
                lastModifiedMs = modMs,
                isEncrypted = encrypted,
                crc32 = if (entry.hasCrc) entry.crcValue else null
            )
        }
    }
}

internal suspend fun ArchiveManager.openSevenZEntryStream(
    resolved: ResolvedArchiveVolumes,
    cleanEntry: String,
    password: CharArray?
): InputStream {
    if (SevenZipNativeBridge.isAvailable()) {
        val localHandle = ensureLocalFilesForNative(resolved)
        val tmpFile = File(stagingRootDir, "7z_entry_${UUID.randomUUID().toString().take(8)}.bin")
        try {
            SevenZipNativeEngine.extractEntryToFile(localHandle.files, ArchiveFormat.SEVEN_Z, cleanEntry, password, tmpFile)
            return TempFileDeletingInputStream(FileInputStream(tmpFile), tmpFile, localHandle.stagedDirToDelete)
        } catch (auth: ArchivePasswordRequiredException) {
            runCatching { tmpFile.delete() }
            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
            throw auth
        } catch (sec: ZipSlipSecurityException) {
            runCatching { tmpFile.delete() }
            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
            throw sec
        } catch (_: Throwable) {
            runCatching { tmpFile.delete() }
            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
        }
    }
    val sevenZ = openSevenZFile(resolved, password)
    try {
        var matched: SevenZArchiveEntry? = null
        while (true) {
            val next = try {
                sevenZ.nextEntry
            } catch (e: PasswordRequiredException) {
                throw ArchivePasswordRequiredException(
                    e.message ?: "Password required for encrypted 7z archive.",
                    wrongPassword = password != null && password.isNotEmpty()
                )
            } catch (io: IOException) {
                throw mapSevenZException(io, password)
            } ?: break
            if (ArchiveSecurityValidator.sanitizeEntryPathOrNull(next.name) == cleanEntry) {
                matched = next
                break
            }
        }
        val targetEntry = matched ?: throw IOException("7z entry not found: $cleanEntry")
        if (targetEntry.isDirectory) throw IOException("Cannot read directory entry: $cleanEntry")
        if (isSevenZEntryEncrypted(targetEntry) && (password == null || password.isEmpty())) {
            throw ArchivePasswordRequiredException("Password required to read $cleanEntry")
        }
        val innerStream = SevenZCurrentEntryInputStream(sevenZ, hasNonEmptyPassword = password != null && password.isNotEmpty())
        return object : FilterInputStream(innerStream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { sevenZ.close() }
                }
            }
        }
    } catch (t: Throwable) {
        runCatching { sevenZ.close() }
        throw t
    }
}

/** Routes all RAR4, RAR5, and CBR listing strictly through BSD `libarchive`. */
internal suspend fun ArchiveManager.listRarEntries(
    resolved: ResolvedArchiveVolumes,
    password: CharArray?
): List<ArchiveEntryInfo> {
    if (!LibarchiveNativeBridge.isAvailable()) {
        throw IOException("BSD libarchive engine is unavailable on this runtime.")
    }
    val localHandle = ensureLocalFilesForNative(resolved)
    return try {
        LibarchiveNativeBridge.listEntries(localHandle.files, password)
    } finally {
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
    }
}

/** Routes all RAR4, RAR5, and CBR single-entry streaming strictly through BSD `libarchive`. */
internal suspend fun ArchiveManager.openRarEntryStream(
    resolved: ResolvedArchiveVolumes,
    cleanEntry: String,
    password: CharArray?
): InputStream {
    if (!LibarchiveNativeBridge.isAvailable()) {
        throw IOException("BSD libarchive engine is unavailable on this runtime.")
    }
    val localHandle = ensureLocalFilesForNative(resolved)
    val tmpFile = File(stagingRootDir, "rar_entry_${UUID.randomUUID().toString().take(8)}.bin")
    return try {
        LibarchiveNativeBridge.extractEntryToTempFile(
            localFiles = localHandle.files,
            cleanEntryPath = cleanEntry,
            password = password,
            tempOutFile = tmpFile
        )
        TempFileDeletingInputStream(FileInputStream(tmpFile), tmpFile, localHandle.stagedDirToDelete)
    } catch (t: Throwable) {
        runCatching { tmpFile.delete() }
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
        throw t
    }
}

/** Routes all RAR4, RAR5, and CBR extraction strictly through BSD `libarchive`. */
internal suspend fun ArchiveManager.extractRarViaLibarchive(
    resolvedVolumes: ResolvedArchiveVolumes,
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
    if (!LibarchiveNativeBridge.isAvailable()) {
        throw IOException("BSD libarchive engine is unavailable on this runtime.")
    }
    val localHandle = ensureLocalFilesForNative(resolvedVolumes)
    try {
        val entries = LibarchiveNativeBridge.listEntries(localHandle.files, pwd)
        val totalEntries = entries.size.coerceAtLeast(1)
        val totalBytes = entries.sumOf { it.uncompressedSizeBytes.coerceAtLeast(0L) }
        if (totalBytes > ArchiveManager.MAX_EXTRACTION_TOTAL_BYTES) {
            throw IOException("RAR archive uncompressed size exceeds safe limit.")
        }
        LibarchiveNativeBridge.extractAll(localHandle.files, pwd) { rawName, isDir, modMs, stream ->
            runBlocking {
                if (stream != null) {
                    stream.use { onEntry(rawName, isDir, modMs, it, totalEntries, totalBytes) }
                } else {
                    onEntry(rawName, isDir, modMs, null, totalEntries, totalBytes)
                }
            }
        }
    } finally {
        runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
    }
}

internal suspend fun ArchiveManager.listTarEntries(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat
): List<ArchiveEntryInfo> {
    val entries = mutableListOf<ArchiveEntryInfo>()
    openTarInputStream(resolved, format).use { tarIn ->
        while (true) {
            coroutineContext.ensureActive()
            val entry = tarIn.nextEntry ?: break
            if (entries.size >= ArchiveManager.MAX_ARCHIVE_ENTRIES) break
            if (entry.isSymbolicLink || entry.isLink) continue
            val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(entry.name) ?: continue
            entries += ArchiveEntryInfo(
                entryPath = sanitized,
                name = sanitized.substringAfterLast('/'),
                isDirectory = entry.isDirectory,
                uncompressedSizeBytes = if (entry.isDirectory) 0L else entry.size.coerceAtLeast(0L),
                compressedSizeBytes = -1L,
                lastModifiedMs = entry.lastModifiedDate?.time ?: 0L,
                isEncrypted = false
            )
        }
    }
    return entries
}

internal suspend fun ArchiveManager.openTarEntryStream(
    resolved: ResolvedArchiveVolumes,
    format: ArchiveFormat,
    cleanEntry: String
): InputStream {
    val tarIn = openTarInputStream(resolved, format)
    try {
        while (true) {
            coroutineContext.ensureActive()
            val next = tarIn.nextEntry ?: break
            if (next.isSymbolicLink || next.isLink) continue
            if (ArchiveSecurityValidator.sanitizeEntryPathOrNull(next.name) == cleanEntry) {
                if (next.isDirectory) throw IOException("Cannot open TAR directory as stream: $cleanEntry")
                return tarIn
            }
        }
        throw IOException("TAR entry not found: $cleanEntry")
    } catch (t: Throwable) {
        runCatching { tarIn.close() }
        throw t
    }
}
