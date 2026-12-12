package com.danielsapps.suite1337.core.explorer.archive

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Abstraction over BSD `libarchive` so Android uses the 16 KB-aligned JNI `.so` while host JVM
 * unit tests can transparently execute via host `bsdtar` (libarchive) or an isolated mock backend.
 */
internal interface LibarchiveBackend {
    fun listEntries(localFiles: List<File>, password: CharArray?): List<ArchiveEntryInfo>
    fun extractEntryToTempFile(
        localFiles: List<File>,
        cleanEntryPath: String,
        password: CharArray?,
        tempOutFile: File
    )
    fun extractAll(
        localFiles: List<File>,
        password: CharArray?,
        onEntry: (
            rawEntryPath: String,
            isDirectory: Boolean,
            lastModifiedMs: Long,
            stream: InputStream?
        ) -> Unit
    )
}

/**
 * Pre-flight RAR4 / RAR5 header inspector used to detect all-zero/empty corruption, encrypted
 * archive headers (before opening in libarchive), encrypted file entries, and raw paths.
 */
internal object RarHeaderInspector {
    private val RAR4_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
    private val RAR5_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)

    data class RarInspection(
        val isRar: Boolean,
        val archiveHeaderEncrypted: Boolean,
        val encryptedEntryNames: Set<String> = emptySet(),
        val rawEntryNames: List<String> = emptyList(),
        val looksCorruptHeader: Boolean = false
    )

    fun hasRarMagic(header: ByteArray, readCount: Int): Boolean =
        startsWith(header, readCount, RAR5_MAGIC) || startsWith(header, readCount, RAR4_MAGIC)

    fun inspectFile(file: File): RarInspection {
        val len = file.length()
        if (len <= 0L) return RarInspection(isRar = false, archiveHeaderEncrypted = false, looksCorruptHeader = true)
        val probeSize = minOf(len, 65_536L).toInt()
        val buf = ByteArray(probeSize)
        val read = FileInputStream(file).use { it.read(buf) }
        if (read <= 0) return RarInspection(isRar = false, archiveHeaderEncrypted = false, looksCorruptHeader = true)
        if (startsWith(buf, read, RAR5_MAGIC)) {
            return inspectRar5(buf, read)
        }
        if (startsWith(buf, read, RAR4_MAGIC)) {
            return inspectRar4(buf, read)
        }
        return RarInspection(isRar = false, archiveHeaderEncrypted = false)
    }

    private fun inspectRar4(buf: ByteArray, read: Int): RarInspection {
        var pos = RAR4_MAGIC.size
        if (pos + 7 > read) {
            return RarInspection(isRar = true, archiveHeaderEncrypted = false, looksCorruptHeader = true)
        }
        val mainType = buf[pos + 2].toInt() and 0xFF
        val mainFlags = readU16Le(buf, pos + 3)
        val mainHeaderSize = readU16Le(buf, pos + 5)
        if (mainType != 0x73 || mainHeaderSize < 7) {
            return RarInspection(isRar = true, archiveHeaderEncrypted = false, looksCorruptHeader = true)
        }
        val archiveEncrypted = (mainFlags and 0x0080) != 0
        if (archiveEncrypted) {
            return RarInspection(isRar = true, archiveHeaderEncrypted = true)
        }
        val encryptedEntries = LinkedHashSet<String>()
        val rawNames = mutableListOf<String>()
        pos += mainHeaderSize
        while (pos + 7 <= read) {
            val hType = buf[pos + 2].toInt() and 0xFF
            val hFlags = readU16Le(buf, pos + 3)
            val hSize = readU16Le(buf, pos + 5)
            if (hSize < 7 || pos + hSize > read) break
            var addSize = 0L
            if ((hFlags and 0x8000) != 0 && pos + 11 <= read) {
                addSize = readU32Le(buf, pos + 7)
            }
            if (hType == 0x74 && pos + 32 <= read) {
                val nameLen = readU16Le(buf, pos + 26)
                val nameEnd = pos + 32 + nameLen
                if (nameEnd <= pos + hSize && nameEnd <= read) {
                    val rawName = String(buf, pos + 32, nameLen, Charsets.UTF_8)
                    rawNames += rawName
                    if ((hFlags and 0x0004) != 0) {
                        encryptedEntries += rawName
                    }
                }
            } else if (hType == 0x7B) {
                break
            }
            val next = pos.toLong() + hSize.toLong() + addSize
            if (next <= pos.toLong() || next > read.toLong()) break
            pos = next.toInt()
        }
        return RarInspection(
            isRar = true,
            archiveHeaderEncrypted = false,
            encryptedEntryNames = encryptedEntries,
            rawEntryNames = rawNames
        )
    }

    private fun inspectRar5(buf: ByteArray, read: Int): RarInspection {
        var pos = RAR5_MAGIC.size
        val encryptedEntries = LinkedHashSet<String>()
        val rawNames = mutableListOf<String>()
        var blockIndex = 0
        while (pos + 6 <= read) {
            pos += 4 // CRC32
            val (hSize, hSizeEnd) = readVint(buf, pos, read) ?: break
            if (hSize <= 0L) break
            val hStart = hSizeEnd
            val hEndLong = hStart.toLong() + hSize
            if (hEndLong > read.toLong()) break
            val hEnd = hEndLong.toInt()

            val (hType, afterType) = readVint(buf, hStart, hEnd) ?: break
            val (hFlags, afterFlags) = readVint(buf, afterType, hEnd) ?: break
            if (blockIndex == 0 && hType == 4L) {
                return RarInspection(isRar = true, archiveHeaderEncrypted = true)
            }
            var cursor = afterFlags
            var extraSize = 0L
            if ((hFlags and 0x01L) != 0L) {
                val (es, next) = readVint(buf, cursor, hEnd) ?: break
                extraSize = es
                cursor = next
            }
            var dataSize = 0L
            if ((hFlags and 0x02L) != 0L) {
                val (ds, next) = readVint(buf, cursor, hEnd) ?: break
                dataSize = ds
                cursor = next
            }
            if (hType == 2L) {
                val (fileFlags, c1) = readVint(buf, cursor, hEnd) ?: break
                val (_, c2) = readVint(buf, c1, hEnd) ?: break
                val (_, c3) = readVint(buf, c2, hEnd) ?: break
                var c = c3
                if ((fileFlags and 0x02L) != 0L) c += 4
                if ((fileFlags and 0x04L) != 0L) c += 4
                val (_, c4) = readVint(buf, c, hEnd) ?: break
                val (_, c5) = readVint(buf, c4, hEnd) ?: break
                val (nameLen, nameStart) = readVint(buf, c5, hEnd) ?: break
                val nameEndLong = nameStart.toLong() + nameLen
                if (nameEndLong <= hEnd.toLong()) {
                    val rawName = String(buf, nameStart, nameLen.toInt(), Charsets.UTF_8)
                    rawNames += rawName
                    if (extraSize > 0L) {
                        var exCur = hEnd - extraSize.toInt()
                        if (exCur in nameEndLong.toInt()..hEnd) {
                            while (exCur < hEnd) {
                                val (recSize, recAfterSize) = readVint(buf, exCur, hEnd) ?: break
                                val (recType, _) = readVint(buf, recAfterSize, hEnd) ?: break
                                if (recType == 1L) encryptedEntries += rawName
                                val nextRec = recAfterSize.toLong() + recSize
                                if (nextRec <= exCur.toLong() || nextRec > hEnd.toLong()) break
                                exCur = nextRec.toInt()
                            }
                        }
                    }
                }
            } else if (hType == 5L) {
                break
            } else if (blockIndex == 0 && hType != 1L) {
                return RarInspection(isRar = true, archiveHeaderEncrypted = false, looksCorruptHeader = true)
            }
            blockIndex++
            val nextBlock = hEnd.toLong() + dataSize
            if (nextBlock <= pos.toLong() || nextBlock > read.toLong()) break
            pos = nextBlock.toInt()
        }
        return RarInspection(
            isRar = true,
            archiveHeaderEncrypted = false,
            encryptedEntryNames = encryptedEntries,
            rawEntryNames = rawNames,
            looksCorruptHeader = blockIndex == 0
        )
    }

    private fun readU16Le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun readU32Le(buf: ByteArray, off: Int): Long =
        (buf[off].toLong() and 0xFFL) or
            ((buf[off + 1].toLong() and 0xFFL) shl 8) or
            ((buf[off + 2].toLong() and 0xFFL) shl 16) or
            ((buf[off + 3].toLong() and 0xFFL) shl 24)

    private fun readVint(buf: ByteArray, start: Int, limit: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var i = start
        while (i < limit && shift < 63) {
            val b = buf[i].toInt() and 0xFF
            i++
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return value to i
            shift += 7
        }
        return null
    }

    private fun startsWith(buf: ByteArray, read: Int, prefix: ByteArray): Boolean {
        if (read < prefix.size) return false
        for (i in prefix.indices) if (buf[i] != prefix[i]) return false
        return true
    }
}

/**
 * Desktop-JVM-only BSD `libarchive` backend invoked exclusively during unit tests when JNI
 * `libarchive-jni.so` is absent. Never instantiated on Android.
 */
internal class HostBsdtarLibarchiveBackend(private val exe: String) : LibarchiveBackend {

    private data class MetaRow(
        val rawPath: String,
        val isDir: Boolean,
        val isLink: Boolean,
        val sizeBytes: Long,
        val isEncrypted: Boolean
    )

    override fun listEntries(localFiles: List<File>, password: CharArray?): List<ArchiveEntryInfo> {
        val primary = localFiles[0]
        val rows = inspectRows(primary, password)
        return rows.mapNotNull { row ->
            if (row.isLink) return@mapNotNull null
            val sanitized = ArchiveSecurityValidator.sanitizeEntryPathOrNull(row.rawPath) ?: return@mapNotNull null
            ArchiveEntryInfo(
                entryPath = sanitized,
                name = sanitized.substringAfterLast('/'),
                isDirectory = row.isDir,
                uncompressedSizeBytes = if (row.isDir) 0L else row.sizeBytes,
                compressedSizeBytes = -1L,
                lastModifiedMs = 0L,
                isEncrypted = row.isEncrypted
            )
        }
    }

    override fun extractEntryToTempFile(
        localFiles: List<File>,
        cleanEntryPath: String,
        password: CharArray?,
        tempOutFile: File
    ) {
        val primary = localFiles[0]
        val rows = inspectRows(primary, password)
        val matched = rows.firstOrNull { row ->
            !row.isLink && ArchiveSecurityValidator.sanitizeEntryPathOrNull(row.rawPath) == cleanEntryPath
        } ?: throw IOException("Archive entry not found: $cleanEntryPath")
        if (matched.isDir) throw IOException("Cannot read directory entry: $cleanEntryPath")
        if (matched.isEncrypted && (password == null || password.isEmpty())) {
            throw ArchivePasswordRequiredException("Password required to read $cleanEntryPath")
        }
        validateSafeBeforeExtract(rows)
        val stageDir = Files.createTempDirectory("suite1337_libarchive_jvm_").toFile()
        try {
            runExtract(primary, stageDir, password)
            val safeExtracted = ArchiveSecurityValidator.resolveSafeLocalTarget(stageDir, cleanEntryPath)
            if (!safeExtracted.isFile) throw IOException("Extracted entry missing: $cleanEntryPath")
            FileInputStream(safeExtracted).use { inp ->
                FileOutputStream(tempOutFile).use { out -> inp.copyTo(out, 64 * 1024) }
            }
        } finally {
            runCatching { stageDir.deleteRecursively() }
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
        val primary = localFiles[0]
        val rows = inspectRows(primary, password)
        validateSafeBeforeExtract(rows)
        if (rows.any { it.isEncrypted } && (password == null || password.isEmpty())) {
            throw ArchivePasswordRequiredException("Password required for encrypted archive.")
        }
        val stageDir = Files.createTempDirectory("suite1337_libarchive_jvm_").toFile()
        try {
            runExtract(primary, stageDir, password)
            for (row in rows) {
                val sanitized = ArchiveSecurityValidator.sanitizeEntryPath(row.rawPath).joinToString("/")
                if (row.isDir) {
                    onEntry(row.rawPath, true, 0L, null)
                } else {
                    val safeExtracted = ArchiveSecurityValidator.resolveSafeLocalTarget(stageDir, sanitized)
                    if (!safeExtracted.isFile) throw ArchiveCorruptException("Missing extracted entry: $sanitized")
                    FileInputStream(safeExtracted).use { inp ->
                        onEntry(row.rawPath, false, safeExtracted.lastModified(), inp)
                    }
                }
            }
        } finally {
            runCatching { stageDir.deleteRecursively() }
        }
    }

    private fun validateSafeBeforeExtract(rows: List<MetaRow>) {
        for (row in rows) {
            if (row.isLink) {
                throw ZipSlipSecurityException("Refusing symlink/hardlink entry in archive: ${row.rawPath}")
            }
            ArchiveSecurityValidator.sanitizeEntryPath(row.rawPath)
        }
    }

    private fun inspectRows(primary: File, password: CharArray?): List<MetaRow> {
        val rarInfo = RarHeaderInspector.inspectFile(primary)
        if (rarInfo.rawEntryNames.isNotEmpty()) {
            rarInfo.rawEntryNames.forEach { raw ->
                if (raw.contains("..") || raw.startsWith("/") || raw.startsWith("\\") || '\u0000' in raw) {
                    ArchiveSecurityValidator.sanitizeEntryPath(raw)
                }
            }
        }
        val namesOut = runCommand(listOf(exe, "-tf", primary.absolutePath), password)
        val verboseOut = runCommand(listOf(exe, "-tvf", primary.absolutePath), password)
        val names = namesOut.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }.toList()
        val verbLines = verboseOut.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }.toList()
        if (names.isEmpty() && rarInfo.isRar && rarInfo.looksCorruptHeader) {
            throw ArchiveCorruptException("Corrupted or truncated RAR archive: ${primary.name}")
        }
        return names.mapIndexed { idx, rawName ->
            val v = verbLines.getOrNull(idx).orEmpty()
            val tokens = v.trim().split(Regex("\\s+"))
            val mode = tokens.firstOrNull().orEmpty()
            val isDir = mode.startsWith('d') || rawName.endsWith('/')
            val isLink = mode.startsWith('l') || mode.startsWith('h')
            val size = tokens.getOrNull(4)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val isEnc = rawName in rarInfo.encryptedEntryNames ||
                rawName.replace('/', '\\') in rarInfo.encryptedEntryNames
            MetaRow(rawName, isDir, isLink, size, isEnc)
        }
    }

    private fun runExtract(primary: File, stageDir: File, password: CharArray?) {
        runCommand(listOf(exe, "-xf", primary.absolutePath, "-C", stageDir.absolutePath), password)
    }

    private fun runCommand(cmd: List<String>, password: CharArray?): String {
        val proc = ProcessBuilder(cmd).start()
        val errBuf = StringBuilder()
        val errThread = Thread {
            runCatching {
                proc.errorStream.bufferedReader(Charsets.UTF_8).use { errBuf.append(it.readText()) }
            }
        }.apply { isDaemon = true; start() }
        return try {
            val outText = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val done = proc.waitFor(30, TimeUnit.SECONDS)
            errThread.join(5_000L)
            if (!done) {
                throw ArchiveCorruptException("libarchive operation timed out.")
            }
            val errText = errBuf.toString().trim()
            if (proc.exitValue() != 0) {
                throw LibarchiveNativeBridge.mapLibarchiveErrorMessage(errText.ifBlank { outText }, password)
            }
            outText
        } finally {
            proc.destroyForcibly()
        }
    }
}
