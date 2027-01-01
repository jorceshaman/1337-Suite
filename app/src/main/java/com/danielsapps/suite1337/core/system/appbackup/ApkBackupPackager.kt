package com.danielsapps.suite1337.core.system.appbackup

import com.danielsapps.suite1337.core.explorer.apk.ApkSplitBundlePlanner
import com.danielsapps.suite1337.core.explorer.archive.ZstdNativeBridge
import com.danielsapps.suite1337.core.explorer.thumbs.StreamingTwoTierHasher
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Arrays
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

data class PackagedArchiveResult(
    val outputFile: File,
    val sizeBytes: Long,
    val hashResult: TwoTierSha256Result,
    val entryCount: Int
)

data class ObbSourceEntry(
    val relativeZipPath: String,
    val sizeBytes: Long,
    val openStream: () -> InputStream
)

/**
 * Pure-JVM signature-preserving APK/split-bundle/XAPK packager, `.tar.zst` data archiver,
 * and Argon2id + AES-256-GCM `.1337enc` encryptor/decryptor.
 *
 * - Standalone `.apk`: byte-for-byte `64 KiB` streaming copy preserving APK v2/v3 signatures & `16 KB` alignment.
 * - Multi-split `.apks` / `.xapk`: `ZipEntry.STORED` entries (pre-computed CRC-32 + exact size, zero full-file RAM buffering)
 *   alongside `icon.png`, SAI `info.json`, optional XAPK `manifest.json`, and `meta.1337apk.json`.
 */
object ApkBackupPackager {
    const val CHUNK_BYTES = 64 * 1024
    private val ENC_MAGIC = "1337ENC1".toByteArray(Charsets.US_ASCII)
    private const val ENC_SALT_BYTES = 16
    private const val ENC_IV_BYTES = 12
    private const val ENC_HEADER_BYTES = 8 + 4 + 4 + 4 + ENC_SALT_BYTES + ENC_IV_BYTES // 44 bytes
    private const val DEFAULT_ARGON2_MEM_KIB = 65_536
    private const val DEFAULT_ARGON2_ITERS = 3
    private const val DEFAULT_ARGON2_LANES = 2

    fun packageStandaloneApk(
        baseApkFile: File,
        outputFile: File,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): PackagedArchiveResult {
        if (!baseApkFile.isFile || baseApkFile.length() <= 0L) {
            throw IOException("Base APK is missing or empty: ${baseApkFile.name}")
        }
        val parent = outputFile.parentFile ?: throw IOException("Missing destination folder.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create folder: ${parent.absolutePath}")
        }
        val total = baseApkFile.length()
        val partFile = File(parent, ".${outputFile.name}.1337part")
        val hasher = StreamingTwoTierHasher(total)
        val buf = ByteArray(CHUNK_BYTES)
        var copied = 0L
        try {
            FileInputStream(baseApkFile).use { inp ->
                FileOutputStream(partFile).use { out ->
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        if (r > 0) {
                            out.write(buf, 0, r)
                            hasher.update(buf, 0, r)
                            copied += r
                            onProgress(copied, total)
                        }
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            TransferIntegrity.verifyOrDelete(partFile, outputFile.name, total)
            commitPartAtomic(partFile, outputFile)
            return PackagedArchiveResult(
                outputFile = outputFile,
                sizeBytes = copied,
                hashResult = hasher.finish(),
                entryCount = 1
            )
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    fun packageSplitBundle(
        baseApkFile: File,
        splitApkFiles: List<File>,
        obbEntries: List<ObbSourceEntry> = emptyList(),
        iconPngBytes: ByteArray? = null,
        meta: ApkBackupSidecarMetadata,
        outputFile: File,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): PackagedArchiveResult {
        if (!baseApkFile.isFile || baseApkFile.length() <= 0L) {
            throw IOException("Base APK is missing or empty: ${baseApkFile.name}")
        }
        val parent = outputFile.parentFile ?: throw IOException("Missing destination folder.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create folder: ${parent.absolutePath}")
        }
        val safeSplits = splitApkFiles.filter { it.isFile && it.length() > 0L }
        val safeObbs = obbEntries.filter { ApkSplitBundlePlanner.isSafeZipEntryPath(it.relativeZipPath) }
        val ext = outputFile.extension.lowercase()
        val isXapk = ext == "xapk" || safeObbs.isNotEmpty()

        val estimatedTotal = baseApkFile.length() +
            safeSplits.sumOf { it.length() } +
            safeObbs.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val partFile = File(parent, ".${outputFile.name}.1337part")
        var copiedTotal = 0L
        var entryCount = 0
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(partFile), CHUNK_BYTES)).use { zos ->
                zos.setLevel(0)
                // 1. base.apk (STORED)
                copiedTotal = writeStoredFileEntry(zos, "base.apk", baseApkFile, copiedTotal, estimatedTotal, onProgress)
                entryCount++

                // 2. All split APKs (STORED, deduplicated safe names)
                val usedNames = HashSet<String>().apply { add("base.apk") }
                for ((idx, splitFile) in safeSplits.withIndex()) {
                    var safeName = splitFile.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .ifBlank { "split_$idx.apk" }
                    if (!safeName.lowercase().endsWith(".apk")) safeName += ".apk"
                    if (!usedNames.add(safeName)) {
                        safeName = "split_${idx}_$safeName"
                        usedNames.add(safeName)
                    }
                    copiedTotal = writeStoredFileEntry(zos, safeName, splitFile, copiedTotal, estimatedTotal, onProgress)
                    entryCount++
                }

                // 3. Optional OBB expansion files (STORED)
                val obbSizes = LinkedHashMap<String, Long>()
                for (obb in safeObbs) {
                    val normPath = obb.relativeZipPath.replace('\\', '/').trimStart('/')
                    val (written, crc) = measureStreamSizeAndCrc(obb.openStream)
                    val entry = ZipEntry(normPath).apply {
                        method = ZipEntry.STORED
                        size = written
                        compressedSize = written
                        this.crc = crc
                    }
                    zos.putNextEntry(entry)
                    obb.openStream().use { inp ->
                        val buf = ByteArray(CHUNK_BYTES)
                        while (true) {
                            val r = inp.read(buf)
                            if (r < 0) break
                            if (r > 0) {
                                zos.write(buf, 0, r)
                                copiedTotal += r
                                onProgress(copiedTotal, estimatedTotal.coerceAtLeast(copiedTotal))
                            }
                        }
                    }
                    zos.closeEntry()
                    obbSizes[normPath] = written
                    entryCount++
                }

                // 4. icon.png (STORED)
                if (iconPngBytes != null && iconPngBytes.isNotEmpty()) {
                    writeStoredByteEntry(zos, "icon.png", iconPngBytes)
                    entryCount++
                }

                // 5. SAI info.json, optional XAPK manifest.json, and meta.1337apk.json (STORED)
                val effectiveMeta = meta.copy(
                    splitEntries = usedNames.filter { it != "base.apk" }.sorted(),
                    obbEntries = obbSizes.keys.toList(),
                    containerExtension = if (isXapk) "xapk" else "apks",
                    archiveFileName = outputFile.name
                )
                writeStoredByteEntry(
                    zos,
                    ApkBackupSidecarMetadata.SAI_INFO_FILE_NAME,
                    effectiveMeta.toSaiInfoJson().toByteArray(StandardCharsets.UTF_8)
                )
                entryCount++
                if (isXapk) {
                    writeStoredByteEntry(
                        zos,
                        ApkBackupSidecarMetadata.XAPK_MANIFEST_FILE_NAME,
                        effectiveMeta.toXapkManifestJson(estimatedTotal, obbSizes).toByteArray(StandardCharsets.UTF_8)
                    )
                    entryCount++
                }
                writeStoredByteEntry(
                    zos,
                    ApkBackupSidecarMetadata.META_FILE_NAME,
                    effectiveMeta.toMetaJson().toByteArray(StandardCharsets.UTF_8)
                )
                entryCount++
                zos.flush()
            }
            FileOutputStream(partFile, true).use { it.fd.sync() }
            if (!TransferIntegrity.hasValidZipCentralDirectory(partFile)) {
                throw IOException("Packaged split bundle failed ZIP Central Directory verification.")
            }
            val finalSize = partFile.length()
            val hashResult = TwoTierFileSha256Hasher.hashFileSync(partFile)
            commitPartAtomic(partFile, outputFile)
            return PackagedArchiveResult(
                outputFile = outputFile,
                sizeBytes = finalSize,
                hashResult = hashResult,
                entryCount = entryCount
            )
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    fun packageDirectoryToTarZst(sourceDir: File, outTarZstFile: File): Long {
        if (!sourceDir.isDirectory) throw IOException("Source directory missing: ${sourceDir.absolutePath}")
        ZstdNativeBridge.ensureLoaded()
        val parent = outTarZstFile.parentFile ?: throw IOException("Missing output folder.")
        if (!parent.exists()) parent.mkdirs()
        val partFile = File(parent, ".${outTarZstFile.name}.1337part")
        try {
            FileOutputStream(partFile).use { fos ->
                BufferedOutputStream(fos, CHUNK_BYTES).use { bos ->
                    ZstdOutputStream(bos, 3).use { zstd ->
                        TarArchiveOutputStream(zstd).apply {
                            setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                        }.use { tar ->
                            val basePath = sourceDir.canonicalPath.trimEnd(File.separatorChar)
                            sourceDir.walkTopDown().forEach { f ->
                                if (f.canonicalPath == basePath) return@forEach
                                val rel = f.canonicalPath.removePrefix(basePath).trimStart(File.separatorChar)
                                    .replace(File.separatorChar, '/')
                                if (rel.isBlank() || rel.split('/').any { it == ".." }) return@forEach
                                val entryName = if (f.isDirectory) "$rel/" else rel
                                val entry = TarArchiveEntry(f, entryName)
                                tar.putArchiveEntry(entry)
                                if (f.isFile) {
                                    FileInputStream(f).use { it.copyTo(tar, CHUNK_BYTES) }
                                }
                                tar.closeArchiveEntry()
                            }
                            tar.finish()
                        }
                    }
                }
                fos.fd.sync()
            }
            commitPartAtomic(partFile, outTarZstFile)
            return outTarZstFile.length()
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    fun extractTarZstToDirectory(tarZstFile: File, targetDir: File) {
        if (!tarZstFile.isFile) throw IOException("Archive not found: ${tarZstFile.name}")
        ZstdNativeBridge.ensureLoaded()
        if (!targetDir.exists()) targetDir.mkdirs()
        val rootCanon = targetDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        BufferedInputStream(FileInputStream(tarZstFile), CHUNK_BYTES).use { bis ->
            ZstdInputStream(bis).use { zstd ->
                TarArchiveInputStream(zstd).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        val cleanRel = entry.name.replace('\\', '/').trimStart('/')
                        if (cleanRel.isBlank() || cleanRel.split('/').any { it == ".." }) continue
                        val outFile = File(targetDir, cleanRel)
                        val outCanon = outFile.canonicalPath
                        if (outCanon != rootCanon.trimEnd(File.separatorChar) && !outCanon.startsWith(rootCanon)) {
                            throw IOException("Blocked Zip-Slip entry in archive: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out -> tar.copyTo(out, CHUNK_BYTES) }
                        }
                    }
                }
            }
        }
    }

    fun encryptFile1337Enc(
        inputFile: File,
        outEncFile: File,
        passphrase: CharArray,
        memoryKiB: Int = DEFAULT_ARGON2_MEM_KIB,
        iterations: Int = DEFAULT_ARGON2_ITERS,
        lanes: Int = DEFAULT_ARGON2_LANES
    ) {
        val passCopy = passphrase.copyOf()
        val partFile = File(outEncFile.parentFile ?: throw IOException("Missing folder"), ".${outEncFile.name}.1337part")
        try {
            val rng = SecureRandom()
            val salt = ByteArray(ENC_SALT_BYTES).also(rng::nextBytes)
            val iv = ByteArray(ENC_IV_BYTES).also(rng::nextBytes)
            val keyBytes = deriveArgon2idKey(passCopy, salt, memoryKiB, iterations, lanes)
            val header = ByteBuffer.allocate(ENC_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
                put(ENC_MAGIC)
                putInt(memoryKiB)
                putInt(iterations)
                putInt(lanes)
                put(salt)
                put(iv)
            }.array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
                updateAAD(header)
            }
            Arrays.fill(keyBytes, 0.toByte())
            FileOutputStream(partFile).use { fos ->
                fos.write(header)
                val buf = ByteArray(CHUNK_BYTES)
                FileInputStream(inputFile).use { inp ->
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        if (r > 0) cipher.update(buf, 0, r)?.let(fos::write)
                    }
                }
                fos.write(cipher.doFinal())
                fos.flush()
                fos.fd.sync()
            }
            commitPartAtomic(partFile, outEncFile)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        } finally {
            Arrays.fill(passCopy, '\u0000')
        }
    }

    fun decryptFile1337Enc(
        encFile: File,
        outFile: File,
        passphrase: CharArray
    ) {
        val passCopy = passphrase.copyOf()
        val partFile = File(outFile.parentFile ?: throw IOException("Missing folder"), ".${outFile.name}.1337part")
        try {
            FileInputStream(encFile).use { inp ->
                val header = ByteArray(ENC_HEADER_BYTES)
                var readHdr = 0
                while (readHdr < ENC_HEADER_BYTES) {
                    val r = inp.read(header, readHdr, ENC_HEADER_BYTES - readHdr)
                    if (r < 0) throw GeneralSecurityException("Truncated .1337enc header.")
                    readHdr += r
                }
                val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
                val magic = ByteArray(8).also { bb.get(it) }
                if (!magic.contentEquals(ENC_MAGIC)) throw GeneralSecurityException("Invalid .1337enc magic.")
                val memKiB = bb.int
                val iters = bb.int
                val lanes = bb.int
                val salt = ByteArray(ENC_SALT_BYTES).also { bb.get(it) }
                val iv = ByteArray(ENC_IV_BYTES).also { bb.get(it) }
                val keyBytes = deriveArgon2idKey(passCopy, salt, memKiB, iters, lanes)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
                    updateAAD(header)
                }
                Arrays.fill(keyBytes, 0.toByte())
                FileOutputStream(partFile).use { fos ->
                    val buf = ByteArray(CHUNK_BYTES)
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        if (r > 0) cipher.update(buf, 0, r)?.let(fos::write)
                    }
                    fos.write(cipher.doFinal())
                    fos.flush()
                    fos.fd.sync()
                }
            }
            commitPartAtomic(partFile, outFile)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        } finally {
            Arrays.fill(passCopy, '\u0000')
        }
    }

    private fun deriveArgon2idKey(
        passphrase: CharArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        lanes: Int
    ): ByteArray {
        val passBytes = String(passphrase).toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(32)
        try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withSalt(salt)
                .withMemoryAsKB(memoryKiB.coerceAtLeast(8_192))
                .withIterations(iterations.coerceAtLeast(1))
                .withParallelism(lanes.coerceAtLeast(1))
                .build()
            Argon2BytesGenerator().apply {
                init(params)
                generateBytes(passBytes, out)
            }
            return out
        } finally {
            Arrays.fill(passBytes, 0.toByte())
        }
    }

    private fun writeStoredFileEntry(
        zos: ZipOutputStream,
        entryName: String,
        file: File,
        startCopied: Long,
        totalEstimated: Long,
        onProgress: (Long, Long) -> Unit
    ): Long {
        val (size, crc) = measureFileSizeAndCrc(file)
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            this.size = size
            compressedSize = size
            this.crc = crc
        }
        zos.putNextEntry(entry)
        var copied = startCopied
        val buf = ByteArray(CHUNK_BYTES)
        FileInputStream(file).use { inp ->
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                if (r > 0) {
                    zos.write(buf, 0, r)
                    copied += r
                    onProgress(copied, totalEstimated.coerceAtLeast(copied))
                }
            }
        }
        zos.closeEntry()
        return copied
    }

    private fun writeStoredByteEntry(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun measureFileSizeAndCrc(file: File): Pair<Long, Long> {
        val crc = CRC32()
        var total = 0L
        val buf = ByteArray(CHUNK_BYTES)
        FileInputStream(file).use { inp ->
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                if (r > 0) {
                    crc.update(buf, 0, r)
                    total += r
                }
            }
        }
        return total to crc.value
    }

    private fun measureStreamSizeAndCrc(openStream: () -> InputStream): Pair<Long, Long> {
        val crc = CRC32()
        var total = 0L
        val buf = ByteArray(CHUNK_BYTES)
        openStream().use { inp ->
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                if (r > 0) {
                    crc.update(buf, 0, r)
                    total += r
                }
            }
        }
        return total to crc.value
    }

    internal fun commitPartAtomic(partFile: File, finalFile: File) {
        if (finalFile.exists() && !finalFile.delete()) {
            throw IOException("Failed to replace existing file: ${finalFile.name}")
        }
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            runCatching { partFile.delete() }
        }
    }

    /** Convenience helper for reading small UTF-8 entries inside backup ZIPs in pure JVM. */
    fun readBoundedUtf8(input: InputStream, maxBytes: Int = 256 * 1024): String {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val r = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (r < 0) break
            if (r > 0) {
                bos.write(buf, 0, r)
                total += r
            }
        }
        return bos.toString(StandardCharsets.UTF_8.name())
    }
}
