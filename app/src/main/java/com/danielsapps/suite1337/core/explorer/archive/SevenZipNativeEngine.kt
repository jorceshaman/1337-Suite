package com.danielsapps.suite1337.core.explorer.archive

import kotlinx.coroutines.CancellationException
import net.sf.sevenzipjbinding.ArchiveFormat as SevenZipFormat
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IArchiveOpenCallback
import net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback
import net.sf.sevenzipjbinding.ICryptoGetTextPassword
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.IInStream
import net.sf.sevenzipjbinding.IOutCreateCallback
import net.sf.sevenzipjbinding.IOutItem7z
import net.sf.sevenzipjbinding.IOutStream
import net.sf.sevenzipjbinding.ISequentialInStream
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.impl.OutItemFactory
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import net.sf.sevenzipjbinding.impl.RandomAccessFileOutStream
import net.sf.sevenzipjbinding.impl.VolumedArchiveInStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Multi-threaded native C++ `7-Zip-JBinding` engine supporting:
 * - 7z LZMA2 / BCJ2 (including AES-256 encrypted headers and split `.7z.001` sets)
 * - ISO9660 / UDF and CAB container browsing & extraction
 * - Strict canonical Zip-Slip blocking and `CharArray` password handling.
 * (All `.rar` / `.cbr` RAR4 & RAR5 operations route exclusively through BSD `libarchive`.)
 */
object SevenZipNativeEngine {

    private const val S_IFMT = 0xF000
    private const val S_IFLNK = 0xA000
    private const val MAX_ARCHIVE_ENTRIES = 100_000
    private const val MAX_EXTRACTION_TOTAL_BYTES = 16L * 1024L * 1024L * 1024L

    fun mapFormat(format: ArchiveFormat): SevenZipFormat? = when (format) {
        ArchiveFormat.SEVEN_Z -> SevenZipFormat.SEVEN_ZIP
        ArchiveFormat.ISO -> null // Auto-detect ISO9660 vs UDF
        ArchiveFormat.CAB -> SevenZipFormat.CAB
        else -> null
    }

    fun listEntries(
        orderedFiles: List<File>,
        format: ArchiveFormat,
        password: CharArray?
    ): List<ArchiveEntryInfo> {
        SevenZipNativeBridge.ensureLoaded()
        return openInArchive(orderedFiles, format, password) { inArchive, _, pwdRequested ->
            val count = inArchive.numberOfItems
            if (count > MAX_ARCHIVE_ENTRIES) {
                throw IOException("Archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
            }
            val result = ArrayList<ArchiveEntryInfo>(count)
            for (i in 0 until count) {
                if (isSymbolicLinkItem(inArchive, i)) continue
                val rawPath = inArchive.getStringProperty(i, PropID.PATH).orEmpty()
                if (rawPath.isBlank()) continue
                val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(rawPath) ?: continue
                val isDir = (inArchive.getProperty(i, PropID.IS_FOLDER) as? Boolean) ?: false
                val size = if (isDir) 0L else ((inArchive.getProperty(i, PropID.SIZE) as? Long) ?: 0L).coerceAtLeast(0L)
                val packed = ((inArchive.getProperty(i, PropID.PACKED_SIZE) as? Long) ?: -1L)
                val modMs = (inArchive.getProperty(i, PropID.LAST_MODIFICATION_TIME) as? Date)?.time ?: 0L
                val encrypted = ((inArchive.getProperty(i, PropID.ENCRYPTED) as? Boolean) ?: false) || pwdRequested
                val crc = (inArchive.getProperty(i, PropID.CRC) as? Int)?.let { it.toLong() and 0xFFFFFFFFL }
                result += ArchiveEntryInfo(
                    entryPath = sanitized,
                    name = sanitized.substringAfterLast('/'),
                    isDirectory = isDir,
                    uncompressedSizeBytes = size,
                    compressedSizeBytes = packed,
                    lastModifiedMs = modMs,
                    isEncrypted = encrypted,
                    crc32 = crc
                )
            }
            result
        }
    }

    fun extractEntryToFile(
        orderedFiles: List<File>,
        format: ArchiveFormat,
        cleanEntryPath: String,
        password: CharArray?,
        tempOutFile: File
    ) {
        SevenZipNativeBridge.ensureLoaded()
        openInArchive(orderedFiles, format, password) { inArchive, _, pwdRequested ->
            val count = inArchive.numberOfItems
            var targetIdx = -1
            var targetEncrypted = false
            for (i in 0 until count) {
                val rawPath = inArchive.getStringProperty(i, PropID.PATH).orEmpty()
                if (ArchiveSecurityValidator.sanitizeEntryPathOrNull(rawPath) == cleanEntryPath) {
                    if (isSymbolicLinkItem(inArchive, i)) {
                        throw ZipSlipSecurityException("Refusing symbolic link entry: $rawPath")
                    }
                    val isDir = (inArchive.getProperty(i, PropID.IS_FOLDER) as? Boolean) ?: false
                    if (isDir) throw IOException("Cannot read directory entry: $cleanEntryPath")
                    targetEncrypted = ((inArchive.getProperty(i, PropID.ENCRYPTED) as? Boolean) ?: false) || pwdRequested
                    targetIdx = i
                    break
                }
            }
            if (targetIdx < 0) throw IOException("Archive entry not found: $cleanEntryPath")
            if (targetEncrypted && (password == null || password.isEmpty())) {
                throw ArchivePasswordRequiredException("Password required to read $cleanEntryPath")
            }

            FileOutputStream(tempOutFile).use { fos ->
                var opResult: ExtractOperationResult? = null
                var failure: Throwable? = null
                val callback = object : IArchiveExtractCallback, ICryptoGetTextPassword {
                    override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
                        if (extractAskMode != ExtractAskMode.EXTRACT || index != targetIdx) return null
                        return ISequentialOutStream { data ->
                            fos.write(data)
                            data.size
                        }
                    }

                    override fun prepareOperation(extractAskMode: ExtractAskMode) = Unit
                    override fun setOperationResult(result: ExtractOperationResult) {
                        opResult = result
                    }

                    override fun setTotal(total: Long) = Unit
                    override fun setCompleted(complete: Long) = Unit
                    override fun cryptoGetTextPassword(): String {
                        if (password == null || password.isEmpty()) {
                            failure = ArchivePasswordRequiredException(
                                "Password required for $cleanEntryPath",
                                wrongPassword = false
                            )
                            return ""
                        }
                        return String(password)
                    }
                }
                try {
                    inArchive.extract(intArrayOf(targetIdx), false, callback)
                } catch (e: SevenZipException) {
                    throw failure ?: mapSevenZipException(e, password, targetEncrypted)
                }
                failure?.let { throw it }
                if (opResult != ExtractOperationResult.OK) {
                    throw mapExtractResult(opResult, password, targetEncrypted, cleanEntryPath)
                }
                fos.flush()
            }
        }
    }

    fun extractAll(
        orderedFiles: List<File>,
        format: ArchiveFormat,
        password: CharArray?,
        onEntryStream: (
            rawEntryName: String,
            isDirectory: Boolean,
            lastModifiedMs: Long,
            stream: InputStream?,
            totalEntriesHint: Int,
            totalBytesHint: Long
        ) -> Unit
    ) {
        SevenZipNativeBridge.ensureLoaded()
        openInArchive(orderedFiles, format, password) { inArchive, _, pwdRequested ->
            val count = inArchive.numberOfItems
            if (count > MAX_ARCHIVE_ENTRIES) {
                throw IOException("Archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
            }
            var totalBytes = 0L
            var anyEncrypted = pwdRequested
            for (i in 0 until count) {
                val rawPath = inArchive.getStringProperty(i, PropID.PATH).orEmpty()
                if (rawPath.isBlank()) continue
                ArchiveSecurityValidator.sanitizeEntryPath(rawPath)
                if (isSymbolicLinkItem(inArchive, i)) {
                    throw ZipSlipSecurityException("Refusing symbolic link entry in archive: $rawPath")
                }
                if ((inArchive.getProperty(i, PropID.ENCRYPTED) as? Boolean) == true) {
                    anyEncrypted = true
                }
                val isDir = (inArchive.getProperty(i, PropID.IS_FOLDER) as? Boolean) ?: false
                if (!isDir) {
                    val sz = ((inArchive.getProperty(i, PropID.SIZE) as? Long) ?: 0L).coerceAtLeast(0L)
                    totalBytes += sz
                    if (totalBytes > MAX_EXTRACTION_TOTAL_BYTES) {
                        throw IOException("Archive uncompressed size exceeds safe limit.")
                    }
                }
            }

            // Emit directories first, then stream files through bounded temp staging to guarantee clean callback lifecycles.
            val fileIndices = mutableListOf<Int>()
            for (i in 0 until count) {
                val rawPath = inArchive.getStringProperty(i, PropID.PATH).orEmpty()
                if (rawPath.isBlank()) continue
                val isDir = (inArchive.getProperty(i, PropID.IS_FOLDER) as? Boolean) ?: false
                val modMs = (inArchive.getProperty(i, PropID.LAST_MODIFICATION_TIME) as? Date)?.time ?: 0L
                if (isDir) {
                    onEntryStream(rawPath, true, modMs, null, count.coerceAtLeast(1), totalBytes)
                } else {
                    fileIndices += i
                }
            }

            if (fileIndices.isEmpty()) return@openInArchive

            val stageDir = Files.createTempDirectory("suite1337_7z_ext_").toFile()
            try {
                var activeOut: FileOutputStream? = null
                var activeTempFile: File? = null
                var activeIndex = -1
                var pendingFailure: Throwable? = null

                val callback = object : IArchiveExtractCallback, ICryptoGetTextPassword {
                    override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
                        if (extractAskMode != ExtractAskMode.EXTRACT) return null
                        val rawPath = inArchive.getStringProperty(index, PropID.PATH).orEmpty()
                        ArchiveSecurityValidator.sanitizeEntryPath(rawPath)
                        val encrypted = ((inArchive.getProperty(index, PropID.ENCRYPTED) as? Boolean) ?: false) || pwdRequested
                        if (encrypted && (password == null || password.isEmpty())) {
                            pendingFailure = ArchivePasswordRequiredException("Password required for $rawPath")
                            return null
                        }
                        runCatching { activeOut?.close() }
                        val tmp = File(stageDir, "entry_${index}_${UUID.randomUUID().toString().take(6)}.bin")
                        activeTempFile = tmp
                        activeIndex = index
                        val fos = FileOutputStream(tmp)
                        activeOut = fos
                        return ISequentialOutStream { data ->
                            fos.write(data)
                            data.size
                        }
                    }

                    override fun prepareOperation(extractAskMode: ExtractAskMode) = Unit

                    override fun setOperationResult(result: ExtractOperationResult) {
                        val out = activeOut
                        val tmp = activeTempFile
                        val idx = activeIndex
                        activeOut = null
                        activeTempFile = null
                        activeIndex = -1
                        runCatching { out?.flush() }
                        runCatching { out?.close() }

                        if (pendingFailure != null) {
                            runCatching { tmp?.delete() }
                            throw SevenZipException(pendingFailure)
                        }
                        val rawPath = if (idx >= 0) inArchive.getStringProperty(idx, PropID.PATH).orEmpty() else ""
                        val encrypted = if (idx >= 0) {
                            ((inArchive.getProperty(idx, PropID.ENCRYPTED) as? Boolean) ?: false) || anyEncrypted
                        } else {
                            anyEncrypted
                        }
                        if (result != ExtractOperationResult.OK) {
                            runCatching { tmp?.delete() }
                            pendingFailure = mapExtractResult(result, password, encrypted, rawPath)
                            throw SevenZipException(pendingFailure)
                        }
                        if (tmp != null && idx >= 0 && rawPath.isNotBlank()) {
                            val modMs = (inArchive.getProperty(idx, PropID.LAST_MODIFICATION_TIME) as? Date)?.time ?: 0L
                            try {
                                tmp.inputStream().use { input ->
                                    onEntryStream(rawPath, false, modMs, input, count.coerceAtLeast(1), totalBytes)
                                }
                            } catch (ce: CancellationException) {
                                pendingFailure = ce
                                throw SevenZipException(ce)
                            } catch (t: Throwable) {
                                pendingFailure = t
                                throw SevenZipException(t)
                            } finally {
                                runCatching { tmp.delete() }
                            }
                        }
                    }

                    override fun setTotal(total: Long) = Unit
                    override fun setCompleted(complete: Long) = Unit

                    override fun cryptoGetTextPassword(): String {
                        if (password == null || password.isEmpty()) {
                            pendingFailure = ArchivePasswordRequiredException(
                                "Password required for encrypted archive.",
                                wrongPassword = false
                            )
                            return ""
                        }
                        return String(password)
                    }
                }

                try {
                    inArchive.extract(fileIndices.toIntArray(), false, callback)
                } catch (e: SevenZipException) {
                    throw pendingFailure ?: mapSevenZipException(e, password, anyEncrypted)
                } finally {
                    runCatching { activeOut?.close() }
                }
                pendingFailure?.let { throw it }
            } finally {
                runCatching { stageDir.deleteRecursively() }
            }
        }
    }

    data class SevenZipCreateEntry(
        val archiveEntryPath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val openInputStream: () -> InputStream
    )

    /**
     * Multi-threaded C++ `7z` LZMA2/BCJ2 archive writer supporting AES-256 header encryption
     * (`setHeaderEncryption(true)`) and optional split `.7z.001` / `.7z.002` volume creation.
     */
    fun createSevenZNative(
        stageDir: File,
        archiveName: String,
        items: List<SevenZipCreateEntry>,
        level: ArchiveCompressionLevel,
        password: CharArray?,
        splitSizeBytes: Long?,
        totalBytes: Long,
        onProgress: (ArchiveProgress) -> Unit
    ): List<File> {
        SevenZipNativeBridge.ensureLoaded()
        val hasPassword = password != null && password.isNotEmpty()
        var splitChannel: MultiVolumeWritableSeekableByteChannel? = null
        var singleRaf: RandomAccessFile? = null
        val singleOutFile = File(stageDir, archiveName)

        val outStream: IOutStream = if (splitSizeBytes != null) {
            val baseName = if (archiveName.lowercase(Locale.US).endsWith(".7z")) {
                archiveName
            } else {
                "$archiveName.7z"
            }
            val ch = MultiVolumeWritableSeekableByteChannel(splitSizeBytes.coerceAtLeast(65_536L)) { partIdx ->
                File(stageDir, "$baseName.${String.format(Locale.US, "%03d", partIdx)}")
            }
            splitChannel = ch
            SeekableByteChannelOutStream(ch)
        } else {
            val raf = RandomAccessFile(singleOutFile, "rw")
            singleRaf = raf
            RandomAccessFileOutStream(raf)
        }

        val outArchive = SevenZip.openOutArchive7z()
        try {
            outArchive.setLevel(
                when (level) {
                    ArchiveCompressionLevel.STORE -> 0
                    ArchiveCompressionLevel.FAST -> 1
                    ArchiveCompressionLevel.NORMAL -> 5
                    ArchiveCompressionLevel.MAXIMUM -> 9
                }
            )
            outArchive.setSolid(level != ArchiveCompressionLevel.STORE)
            outArchive.setThreadCount(Runtime.getRuntime().availableProcessors().coerceIn(2, 8))
            if (hasPassword) {
                outArchive.setHeaderEncryption(true)
            }

            val baseCallback = object : IOutCreateCallback<IOutItem7z> {
                private var lastCompleted = 0L

                override fun setOperationResult(operationResultOk: Boolean) {
                    if (!operationResultOk) {
                        throw SevenZipException("7-Zip native compression failed for entry.")
                    }
                }

                override fun getItemInformation(index: Int, outItemFactory: OutItemFactory<IOutItem7z>): IOutItem7z {
                    val item = items[index]
                    return outItemFactory.createOutItem().apply {
                        propertyPath = item.archiveEntryPath.trimEnd('/')
                        propertyIsDir = item.isDirectory
                        if (!item.isDirectory) {
                            dataSize = item.sizeBytes
                        }
                        if (item.lastModifiedMs > 0L) {
                            propertyLastModificationTime = Date(item.lastModifiedMs)
                        }
                    }
                }

                override fun getStream(index: Int): ISequentialInStream? {
                    val item = items[index]
                    if (item.isDirectory) return null
                    val raw = item.openInputStream()
                    return object : ISequentialInStream {
                        override fun read(data: ByteArray): Int {
                            val read = raw.read(data)
                            return if (read < 0) 0 else read
                        }
                        override fun close() {
                            runCatching { raw.close() }
                        }
                    }
                }

                override fun setTotal(total: Long) = Unit

                override fun setCompleted(complete: Long) {
                    lastCompleted = complete.coerceAtLeast(lastCompleted)
                    onProgress(
                        ArchiveProgress(
                            operationTitle = "Compressing $archiveName",
                            currentEntryName = archiveName,
                            processedEntries = 0,
                            totalEntries = items.size,
                            bytesProcessed = lastCompleted,
                            totalBytesEstimated = totalBytes
                        )
                    )
                }
            }
            val callback: IOutCreateCallback<IOutItem7z> = if (hasPassword) {
                object : IOutCreateCallback<IOutItem7z> by baseCallback, ICryptoGetTextPassword {
                    override fun cryptoGetTextPassword(): String = String(password)
                }
            } else {
                baseCallback
            }

            outArchive.createArchive(outStream, items.size, callback)
        } finally {
            runCatching { outArchive.close() }
            runCatching { splitChannel?.close() }
            runCatching { singleRaf?.close() }
        }
        return splitChannel?.createdFiles() ?: listOf(singleOutFile)
    }

    private fun <T> openInArchive(
        orderedFiles: List<File>,
        format: ArchiveFormat,
        password: CharArray?,
        block: (IInArchive, List<RandomAccessFile>, Boolean) -> T
    ): T {
        if (orderedFiles.isEmpty()) throw IOException("No archive files provided.")
        val openedRafs = mutableListOf<RandomAccessFile>()
        val byNameLower = orderedFiles.associateBy { it.name.lowercase(Locale.US) }
        val firstFile = orderedFiles[0]
        var passwordRequested = false

        val callback = object : IArchiveOpenCallback, IArchiveOpenVolumeCallback, ICryptoGetTextPassword {
            override fun setTotal(files: Long?, bytes: Long?) = Unit
            override fun setCompleted(files: Long?, bytes: Long?) = Unit

            override fun getProperty(propID: PropID): Any? = when (propID) {
                PropID.NAME -> firstFile.name
                PropID.SIZE -> firstFile.length()
                else -> null
            }

            override fun getStream(filename: String): IInStream? {
                val baseName = filename.replace('\\', '/').substringAfterLast('/').lowercase(Locale.US)
                val target = byNameLower[baseName] ?: File(firstFile.parentFile, baseName).takeIf { it.isFile } ?: return null
                val raf = RandomAccessFile(target, "r")
                openedRafs += raf
                return RandomAccessFileInStream(raf)
            }

            override fun cryptoGetTextPassword(): String {
                passwordRequested = true
                if (password == null || password.isEmpty()) {
                    throw SevenZipException("Password required for encrypted archive headers.")
                }
                return String(password)
            }
        }

        val inStream: IInStream = if (orderedFiles.size > 1 &&
            firstFile.name.matches(Regex(".*\\.001$", RegexOption.IGNORE_CASE))
        ) {
            VolumedArchiveInStream(firstFile.name, callback)
        } else {
            val raf = RandomAccessFile(firstFile, "r")
            openedRafs += raf
            RandomAccessFileInStream(raf)
        }

        val sevenFormat = mapFormat(format)
        var inArchive: IInArchive? = null
        try {
            inArchive = try {
                SevenZip.openInArchive(sevenFormat, inStream, callback)
            } catch (e: SevenZipException) {
                throw mapSevenZipException(e, password, passwordRequested)
            }
            if (inArchive == null) {
                throw IOException("7-Zip could not recognize archive format: ${firstFile.name}")
            }
            return block(inArchive, openedRafs, passwordRequested)
        } finally {
            runCatching { inArchive?.close() }
            runCatching { inStream.close() }
            openedRafs.forEach { runCatching { it.close() } }
        }
    }

    private fun isSymbolicLinkItem(inArchive: IInArchive, index: Int): Boolean {
        val sym = inArchive.getStringProperty(index, PropID.SYM_LINK)
        if (!sym.isNullOrBlank()) return true
        val posix = (inArchive.getProperty(index, PropID.POSIX_ATTRIB) as? Int) ?: return false
        return (posix and S_IFMT) == S_IFLNK
    }

    private fun mapSevenZipException(
        ex: SevenZipException,
        password: CharArray?,
        pwdRequested: Boolean
    ): Throwable {
        val msg = ex.message.orEmpty()
        val hasPwd = password != null && password.isNotEmpty()
        return if (pwdRequested ||
            msg.contains("password", ignoreCase = true) ||
            msg.contains("encrypted", ignoreCase = true) ||
            msg.contains("wrong password", ignoreCase = true) ||
            (hasPwd && msg.contains("data error", ignoreCase = true))
        ) {
            ArchivePasswordRequiredException(
                if (hasPwd) "Incorrect archive password." else "Password required for encrypted archive.",
                wrongPassword = hasPwd
            )
        } else {
            ex
        }
    }

    private fun mapExtractResult(
        result: ExtractOperationResult?,
        password: CharArray?,
        encrypted: Boolean,
        entryName: String
    ): Throwable {
        val hasPwd = password != null && password.isNotEmpty()
        return when (result) {
            ExtractOperationResult.WRONG_PASSWORD ->
                ArchivePasswordRequiredException("Incorrect password for $entryName.", wrongPassword = true)
            ExtractOperationResult.DATAERROR, ExtractOperationResult.CRCERROR ->
                if (encrypted) {
                    ArchivePasswordRequiredException(
                        if (hasPwd) "Incorrect password for $entryName." else "Password required for $entryName.",
                        wrongPassword = hasPwd
                    )
                } else {
                    IOException("Archive extraction error ($result) on $entryName")
                }
            else -> IOException("Archive extraction failed ($result) on $entryName")
        }
    }

    private class SeekableByteChannelOutStream(
        private val channel: MultiVolumeWritableSeekableByteChannel
    ) : IOutStream {
        override fun seek(offset: Long, seekOrigin: Int): Long {
            val next = when (seekOrigin) {
                0 -> offset
                1 -> channel.position() + offset
                2 -> channel.size() + offset
                else -> offset
            }.coerceAtLeast(0L)
            channel.position(next)
            return channel.position()
        }

        override fun setSize(newSize: Long) {
            channel.truncate(newSize.coerceAtLeast(0L))
        }

        override fun write(data: ByteArray): Int {
            val buf = ByteBuffer.wrap(data)
            var written = 0
            while (buf.hasRemaining()) {
                written += channel.write(buf)
            }
            return written
        }
    }
}
