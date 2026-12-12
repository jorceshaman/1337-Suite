package com.danielsapps.suite1337.core.explorer.archive

import me.zhanghai.android.libarchive.Archive as LibArchive
import me.zhanghai.android.libarchive.ArchiveEntry as LibArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException as LibArchiveException
import net.sf.sevenzipjbinding.SevenZip
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Pure-Kotlin ELF64 / ELF32 `PT_LOAD` page-alignment inspector validating Android 15+ 16 KB
 * (`0x4000`) alignment and virtual-address/file-offset congruence rules.
 */
object Elf16KbAlignmentVerifier {

    const val PAGE_SIZE_16KB: Long = 16_384L
    private const val PT_LOAD = 1

    fun verify16KbLoadAlignment(elfBytes: ByteArray): Boolean {
        if (elfBytes.size < 64) return false
        if (elfBytes[0] != 0x7F.toByte() ||
            elfBytes[1] != 'E'.code.toByte() ||
            elfBytes[2] != 'L'.code.toByte() ||
            elfBytes[3] != 'F'.code.toByte()
        ) {
            return false
        }
        val elfClass = elfBytes[4].toInt() and 0xFF
        val dataEncoding = elfBytes[5].toInt() and 0xFF
        val byteOrder = when (dataEncoding) {
            1 -> ByteOrder.LITTLE_ENDIAN
            2 -> ByteOrder.BIG_ENDIAN
            else -> return false
        }
        val buf = ByteBuffer.wrap(elfBytes).order(byteOrder)
        val is64Bit = when (elfClass) {
            2 -> true
            1 -> false
            else -> return false
        }
        val phoff = if (is64Bit) buf.getLong(32) else buf.getInt(28).toLong() and 0xFFFFFFFFL
        val phentsize = buf.getShort(if (is64Bit) 54 else 42).toInt() and 0xFFFF
        val phnum = buf.getShort(if (is64Bit) 56 else 44).toInt() and 0xFFFF
        if (phoff <= 0L || phnum <= 0 || phentsize < (if (is64Bit) 56 else 32)) return false

        var foundLoad = false
        for (i in 0 until phnum) {
            val offLong = phoff + i.toLong() * phentsize.toLong()
            if (offLong < 0L || offLong + phentsize > elfBytes.size) return false
            val off = offLong.toInt()
            val pType = buf.getInt(off)
            if (pType != PT_LOAD) continue
            foundLoad = true
            val pOffset: Long
            val pVaddr: Long
            val pAlign: Long
            if (is64Bit) {
                pOffset = buf.getLong(off + 8)
                pVaddr = buf.getLong(off + 16)
                pAlign = buf.getLong(off + 48)
            } else {
                pOffset = buf.getInt(off + 4).toLong() and 0xFFFFFFFFL
                pVaddr = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL
                pAlign = buf.getInt(off + 28).toLong() and 0xFFFFFFFFL
            }
            if (pAlign < PAGE_SIZE_16KB) return false
            if ((pAlign and (pAlign - 1L)) != 0L) return false
            val diff = pVaddr - pOffset
            if (Math.floorMod(diff, PAGE_SIZE_16KB) != 0L) return false
        }
        return foundLoad
    }
}

/**
 * Thread-safe loader for `7-Zip-JBinding-4Android` on Android (`arm64-v8a` / `x86_64` 16 KB `.so`)
 * and `sevenzipjbinding-all-platforms` on host JVM unit-test forks using per-process unique temp
 * directories so 8 parallel test workers never collide on extracted DLLs.
 */
object SevenZipNativeBridge {

    private val lock = Any()

    @Volatile
    private var initAttempted = false

    @Volatile
    private var available = false

    fun isAvailable(): Boolean {
        if (initAttempted) return available
        return runCatching {
            ensureLoaded()
            true
        }.getOrDefault(false)
    }

    fun ensureLoaded() {
        if (SevenZip.isInitializedSuccessfully()) {
            available = true
            initAttempted = true
            return
        }
        synchronized(lock) {
            if (SevenZip.isInitializedSuccessfully()) {
                available = true
                initAttempted = true
                return
            }
            initAttempted = true

            val androidLoaded = runCatching {
                System.loadLibrary("7-Zip-JBinding")
                SevenZip.initLoadedLibraries()
                SevenZip.isInitializedSuccessfully()
            }.getOrDefault(false)
            if (androidLoaded) {
                available = true
                return
            }

            val platformDir = resolveHostPlatformDir()
                ?: throw UnsatisfiedLinkError(
                    "Unsupported host OS/arch for 7-Zip-JBinding: ${System.getProperty("os.name")} / ${System.getProperty("os.arch")}"
                )
            val propsPath = "$platformDir/sevenzipjbinding-lib.properties"
            val propsStream = SevenZipNativeBridge::class.java.classLoader?.getResourceAsStream(propsPath)
                ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(propsPath)
                ?: throw UnsatisfiedLinkError("Missing 7-Zip-JBinding properties resource: $propsPath")

            val props = Properties()
            propsStream.use { props.load(it) }

            val libNames = buildList {
                var idx = 1
                while (true) {
                    val name = props.getProperty("lib.$idx.name")?.trim()?.takeIf { it.isNotEmpty() } ?: break
                    add(name)
                    idx++
                }
            }
            if (libNames.isEmpty()) {
                throw UnsatisfiedLinkError("No native libraries declared in $propsPath")
            }

            val uniqueDir = Files.createTempDirectory("suite1337_7z_jvm_").toFile().apply {
                deleteOnExit()
            }
            val loadedFiles = mutableListOf<File>()
            for (libName in libNames) {
                val resPath = "$platformDir/$libName"
                val libStream = SevenZipNativeBridge::class.java.classLoader?.getResourceAsStream(resPath)
                    ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(resPath)
                    ?: throw UnsatisfiedLinkError("Missing native library resource: $resPath")
                val outFile = File(uniqueDir, libName).apply { deleteOnExit() }
                libStream.use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
                loadedFiles += outFile
            }
            loadedFiles.asReversed().forEach { System.load(it.absolutePath) }
            SevenZip.initLoadedLibraries()
            if (!SevenZip.isInitializedSuccessfully()) {
                val err = SevenZip.getLastInitializationException()
                throw UnsatisfiedLinkError("7-Zip-JBinding native init failed: ${err?.message ?: "unknown"}")
            }
            available = true
        }
    }

    private fun resolveHostPlatformDir(): String? {
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        val osArch = System.getProperty("os.arch").orEmpty().lowercase(Locale.US)
        return when {
            osName.startsWith("win") && (osArch == "amd64" || osArch == "x86_64") -> "Windows-amd64"
            osName.startsWith("win") && (osArch == "x86" || osArch == "i386") -> "Windows-x86"
            (osName.contains("nux") || osName.contains("nix")) && (osArch == "amd64" || osArch == "x86_64") -> "Linux-amd64"
            (osName.contains("nux") || osName.contains("nix")) && (osArch == "i386" || osArch == "i686") -> "Linux-i386"
            (osName.contains("mac") || osName.contains("darwin")) && (osArch == "x86_64" || osArch == "amd64") -> "Mac-x86_64"
            (osName.contains("mac") || osName.contains("darwin")) && (osArch == "aarch64" || osArch == "arm64") -> "Mac-arm64"
            else -> null
        }
    }
}

/**
 * Streaming, Zip-Slip-safe wrapper over `16 KB`-aligned BSD `libarchive`
 * (`me.zhanghai.android.libarchive:library`) handling RAR4, RAR5, multi-volume RAR, CBR comics,
 * 7z, ZIP, TAR, Zstd, ISO9660, and CAB reading/extraction.
 */
object LibarchiveNativeBridge {

    private const val MAX_ARCHIVE_ENTRIES = 100_000
    private const val MAX_EXTRACTION_TOTAL_BYTES = 16L * 1024L * 1024L * 1024L

    private val lock = Any()
    private val testBackendOverride = ThreadLocal<LibarchiveBackend?>()

    @Volatile
    private var jniChecked = false

    @Volatile
    private var jniAvailable = false

    @Volatile
    private var hostBsdtarChecked = false

    @Volatile
    private var hostBsdtarExe: String? = null

    internal fun <T> withBackendForTest(backend: LibarchiveBackend, block: () -> T): T {
        val prev = testBackendOverride.get()
        testBackendOverride.set(backend)
        return try {
            block()
        } finally {
            testBackendOverride.set(prev)
        }
    }

    fun isAvailable(): Boolean {
        if (testBackendOverride.get() != null) return true
        if (isJniAvailable()) return true
        return !isAndroidRuntime() && resolveHostBsdtarExecutable() != null
    }

    fun listEntries(
        localFiles: List<File>,
        password: CharArray?
    ): List<ArchiveEntryInfo> {
        val backend = resolveActiveBackend()
        val inspection = validateNonEmptyNonZeroHeader(localFiles, password)
        val entries = backend.listEntries(localFiles, password)
        if (entries.isEmpty() && inspection.isRar && inspection.looksCorruptHeader) {
            throw ArchiveCorruptException("Corrupted or truncated RAR header: ${localFiles.firstOrNull()?.name.orEmpty()}")
        }
        return entries
    }

    fun extractEntryToTempFile(
        localFiles: List<File>,
        cleanEntryPath: String,
        password: CharArray?,
        tempOutFile: File
    ) {
        val backend = resolveActiveBackend()
        validateNonEmptyNonZeroHeader(localFiles, password)
        backend.extractEntryToTempFile(localFiles, cleanEntryPath, password, tempOutFile)
    }

    fun extractAll(
        localFiles: List<File>,
        password: CharArray?,
        onEntry: (
            rawEntryPath: String,
            isDirectory: Boolean,
            lastModifiedMs: Long,
            stream: InputStream?
        ) -> Unit
    ) {
        val backend = resolveActiveBackend()
        validateNonEmptyNonZeroHeader(localFiles, password)
        backend.extractAll(localFiles, password, onEntry)
    }

    private fun resolveActiveBackend(): LibarchiveBackend {
        testBackendOverride.get()?.let { return it }
        if (isJniAvailable()) return AndroidJniLibarchiveBackend
        if (!isAndroidRuntime()) {
            resolveHostBsdtarExecutable()?.let { return HostBsdtarLibarchiveBackend(it) }
        }
        throw UnsatisfiedLinkError("libarchive-jni is not loaded on this runtime.")
    }

    private fun isJniAvailable(): Boolean {
        if (jniChecked) return jniAvailable
        synchronized(lock) {
            if (jniChecked) return jniAvailable
            jniChecked = true
            jniAvailable = runCatching {
                System.loadLibrary("archive-jni")
                LibArchive.versionNumber() > 0
            }.getOrDefault(false)
            return jniAvailable
        }
    }

    private fun isAndroidRuntime(): Boolean {
        val vmName = System.getProperty("java.vm.name").orEmpty()
        val vendor = System.getProperty("java.vendor").orEmpty()
        return vmName.contains("Dalvik", ignoreCase = true) ||
            vmName.contains("ART", ignoreCase = true) ||
            vendor.contains("Android", ignoreCase = true)
    }

    private fun resolveHostBsdtarExecutable(): String? {
        if (hostBsdtarChecked) return hostBsdtarExe
        synchronized(lock) {
            if (hostBsdtarChecked) return hostBsdtarExe
            hostBsdtarChecked = true
            val candidates = listOf(
                "C:\\Windows\\System32\\tar.exe",
                "bsdtar",
                "tar"
            )
            hostBsdtarExe = candidates.firstOrNull { candidate ->
                if (candidate.contains('\\') && !File(candidate).isFile) return@firstOrNull false
                runCatching {
                    val proc = ProcessBuilder(candidate, "--version")
                        .redirectErrorStream(true)
                        .start()
                    try {
                        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val finished = proc.waitFor(5, TimeUnit.SECONDS)
                        finished && proc.exitValue() == 0 && output.contains("libarchive", ignoreCase = true)
                    } finally {
                        proc.destroyForcibly()
                    }
                }.getOrDefault(false)
            }
            return hostBsdtarExe
        }
    }

    private fun validateNonEmptyNonZeroHeader(
        localFiles: List<File>,
        password: CharArray?
    ): RarHeaderInspector.RarInspection {
        if (localFiles.isEmpty()) {
            throw ArchiveCorruptException("No archive files provided.")
        }
        val first = localFiles[0]
        if (!first.isFile || first.length() <= 0L) {
            throw ArchiveCorruptException("Archive file is empty or missing: ${first.name}")
        }
        val probe = ByteArray(minOf(first.length(), 4096L).toInt())
        val readCount = FileInputStream(first).use { it.read(probe) }
        if (readCount <= 0) {
            throw ArchiveCorruptException("Archive file could not be read: ${first.name}")
        }
        var allZero = true
        for (i in 0 until readCount) {
            if (probe[i] != 0.toByte()) {
                allZero = false
                break
            }
        }
        if (allZero) {
            throw ArchiveCorruptException("Archive header is all-zero / corrupted: ${first.name}")
        }
        val inspection = RarHeaderInspector.inspectFile(first)
        if (inspection.archiveHeaderEncrypted && (password == null || password.isEmpty())) {
            throw ArchivePasswordRequiredException(
                "Password required for encrypted RAR archive headers.",
                wrongPassword = false
            )
        }
        return inspection
    }

    internal fun mapLibarchiveErrorMessage(
        message: String,
        password: CharArray?,
        cause: Throwable? = null
    ): Throwable {
        val msg = message.trim()
        val hasPwd = password != null && password.isNotEmpty()
        return if (msg.contains("passphrase", ignoreCase = true) ||
            msg.contains("password", ignoreCase = true) ||
            msg.contains("encrypted", ignoreCase = true) ||
            msg.contains("encryption", ignoreCase = true) ||
            msg.contains("decryption", ignoreCase = true)
        ) {
            ArchivePasswordRequiredException(
                if (hasPwd) "Incorrect archive password." else "Password required for encrypted archive.",
                wrongPassword = hasPwd
            )
        } else {
            ArchiveCorruptException(
                msg.ifBlank { "Corrupted or unsupported archive header." },
                cause = cause
            )
        }
    }

    private object AndroidJniLibarchiveBackend : LibarchiveBackend {
        override fun listEntries(localFiles: List<File>, password: CharArray?): List<ArchiveEntryInfo> {
            val entries = mutableListOf<ArchiveEntryInfo>()
            withConfiguredReader(localFiles, password) { archivePtr ->
                while (true) {
                    if (entries.size >= MAX_ARCHIVE_ENTRIES) {
                        throw IOException("Archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
                    }
                    val entryPtr = try {
                        LibArchive.readNextHeader(archivePtr)
                    } catch (ex: LibArchiveException) {
                        throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
                    }
                    if (entryPtr == 0L) break
                    val ft = LibArchiveEntry.filetype(entryPtr)
                    if (ft == LibArchiveEntry.AE_IFLNK || LibArchiveEntry.hardlinkIsSet(entryPtr)) {
                        continue
                    }
                    val rawPath = LibArchiveEntry.pathnameUtf8(entryPtr)
                        ?: LibArchiveEntry.pathname(entryPtr)?.toString(Charsets.UTF_8)
                        ?: continue
                    val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(rawPath) ?: continue
                    val isDir = ft == LibArchiveEntry.AE_IFDIR
                    val size = if (isDir || !LibArchiveEntry.sizeIsSet(entryPtr)) 0L else LibArchiveEntry.size(entryPtr).coerceAtLeast(0L)
                    val mtimeMs = if (LibArchiveEntry.mtimeIsSet(entryPtr)) LibArchiveEntry.mtime(entryPtr) * 1000L else 0L
                    val isEncrypted = LibArchiveEntry.isEncrypted(entryPtr) ||
                        LibArchiveEntry.isDataEncrypted(entryPtr) ||
                        LibArchiveEntry.isMetadataEncrypted(entryPtr)
                    entries += ArchiveEntryInfo(
                        entryPath = sanitized,
                        name = sanitized.substringAfterLast('/'),
                        isDirectory = isDir,
                        uncompressedSizeBytes = size,
                        compressedSizeBytes = -1L,
                        lastModifiedMs = mtimeMs,
                        isEncrypted = isEncrypted
                    )
                }
            }
            return entries
        }

        override fun extractEntryToTempFile(
            localFiles: List<File>,
            cleanEntryPath: String,
            password: CharArray?,
            tempOutFile: File
        ) {
            var found = false
            val directBuf = ByteBuffer.allocateDirect(64 * 1024)
            withConfiguredReader(localFiles, password) { archivePtr ->
                while (true) {
                    val entryPtr = try {
                        LibArchive.readNextHeader(archivePtr)
                    } catch (ex: LibArchiveException) {
                        throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
                    }
                    if (entryPtr == 0L) break
                    val ft = LibArchiveEntry.filetype(entryPtr)
                    if (ft == LibArchiveEntry.AE_IFLNK || LibArchiveEntry.hardlinkIsSet(entryPtr)) {
                        LibArchive.readDataSkip(archivePtr)
                        continue
                    }
                    val rawPath = LibArchiveEntry.pathnameUtf8(entryPtr)
                        ?: LibArchiveEntry.pathname(entryPtr)?.toString(Charsets.UTF_8)
                        ?: ""
                    if (ArchiveSecurityValidator.sanitizeEntryPathOrNull(rawPath) == cleanEntryPath) {
                        if (ft == LibArchiveEntry.AE_IFDIR) {
                            throw IOException("Cannot read directory entry: $cleanEntryPath")
                        }
                        val encrypted = LibArchiveEntry.isEncrypted(entryPtr) ||
                            LibArchiveEntry.isDataEncrypted(entryPtr)
                        if (encrypted && (password == null || password.isEmpty())) {
                            throw ArchivePasswordRequiredException("Password required to read $cleanEntryPath")
                        }
                        FileOutputStream(tempOutFile).use { fos ->
                            val chunk = ByteArray(64 * 1024)
                            var written = 0L
                            while (true) {
                                directBuf.clear()
                                try {
                                    LibArchive.readData(archivePtr, directBuf)
                                } catch (ex: LibArchiveException) {
                                    throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
                                }
                                directBuf.flip()
                                if (!directBuf.hasRemaining()) break
                                val count = directBuf.remaining()
                                written += count
                                if (written > MAX_EXTRACTION_TOTAL_BYTES) {
                                    throw IOException("Archive entry exceeds safe extraction limit.")
                                }
                                directBuf.get(chunk, 0, count)
                                fos.write(chunk, 0, count)
                            }
                            fos.flush()
                        }
                        found = true
                        break
                    } else {
                        LibArchive.readDataSkip(archivePtr)
                    }
                }
            }
            if (!found) {
                runCatching { tempOutFile.delete() }
                throw IOException("Archive entry not found: $cleanEntryPath")
            }
        }

        override fun extractAll(
            localFiles: List<File>,
            password: CharArray?,
            onEntry: (
                rawEntryPath: String,
                isDirectory: Boolean,
                lastModifiedMs: Long,
                stream: InputStream?
            ) -> Unit
        ) {
            val directBuf = ByteBuffer.allocateDirect(64 * 1024)
            var countEntries = 0
            withConfiguredReader(localFiles, password) { archivePtr ->
                while (true) {
                    val entryPtr = try {
                        LibArchive.readNextHeader(archivePtr)
                    } catch (ex: LibArchiveException) {
                        throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
                    }
                    if (entryPtr == 0L) break
                    if (++countEntries > MAX_ARCHIVE_ENTRIES) {
                        throw IOException("Archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
                    }
                    val ft = LibArchiveEntry.filetype(entryPtr)
                    if (ft == LibArchiveEntry.AE_IFLNK || LibArchiveEntry.hardlinkIsSet(entryPtr)) {
                        val rawLink = LibArchiveEntry.pathnameUtf8(entryPtr).orEmpty()
                        throw ZipSlipSecurityException("Refusing symlink/hardlink entry in archive: $rawLink")
                    }
                    val rawPath = LibArchiveEntry.pathnameUtf8(entryPtr)
                        ?: LibArchiveEntry.pathname(entryPtr)?.toString(Charsets.UTF_8)
                        ?: continue
                    ArchiveSecurityValidator.sanitizeEntryPath(rawPath)
                    val isDir = ft == LibArchiveEntry.AE_IFDIR
                    val mtimeMs = if (LibArchiveEntry.mtimeIsSet(entryPtr)) LibArchiveEntry.mtime(entryPtr) * 1000L else 0L
                    if (isDir) {
                        onEntry(rawPath, true, mtimeMs, null)
                    } else {
                        val encrypted = LibArchiveEntry.isEncrypted(entryPtr) ||
                            LibArchiveEntry.isDataEncrypted(entryPtr)
                        if (encrypted && (password == null || password.isEmpty())) {
                            throw ArchivePasswordRequiredException("Password required to extract $rawPath")
                        }
                        val entryStream = object : InputStream() {
                            private val single = ByteArray(1)
                            override fun read(): Int = if (read(single, 0, 1) == 1) single[0].toInt() and 0xFF else -1
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (len == 0) return 0
                                directBuf.clear()
                                directBuf.limit(minOf(len, directBuf.capacity()))
                                try {
                                    LibArchive.readData(archivePtr, directBuf)
                                } catch (ex: LibArchiveException) {
                                    throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
                                }
                                directBuf.flip()
                                if (!directBuf.hasRemaining()) return -1
                                val n = directBuf.remaining()
                                directBuf.get(b, off, n)
                                return n
                            }
                        }
                        onEntry(rawPath, false, mtimeMs, entryStream)
                    }
                }
            }
        }

        private fun withConfiguredReader(
            localFiles: List<File>,
            password: CharArray?,
            block: (Long) -> Unit
        ) {
            val archivePtr = LibArchive.readNew()
            if (archivePtr == 0L) throw IOException("Failed to allocate native libarchive reader.")
            var passphraseBytes: ByteArray? = null
            try {
                LibArchive.readSupportFilterAll(archivePtr)
                LibArchive.readSupportFormatAll(archivePtr)
                if (password != null && password.isNotEmpty()) {
                    val utf8 = String(password).toByteArray(Charsets.UTF_8)
                    passphraseBytes = utf8
                    LibArchive.readAddPassphrase(archivePtr, utf8)
                    utf8.fill(0)
                }
                if (localFiles.size == 1) {
                    LibArchive.readOpenFileName(archivePtr, localFiles[0].absolutePath.toByteArray(Charsets.UTF_8), 64 * 1024L)
                } else {
                    val names = localFiles.map { it.absolutePath.toByteArray(Charsets.UTF_8) }.toTypedArray()
                    LibArchive.readOpenFileNames(archivePtr, names, 64 * 1024L)
                }
                block(archivePtr)
            } catch (ex: LibArchiveException) {
                throw mapLibarchiveErrorMessage(ex.message.orEmpty(), password, ex)
            } finally {
                passphraseBytes?.fill(0)
                runCatching { LibArchive.readClose(archivePtr) }
                runCatching { LibArchive.free(archivePtr) }
            }
        }
    }

}
