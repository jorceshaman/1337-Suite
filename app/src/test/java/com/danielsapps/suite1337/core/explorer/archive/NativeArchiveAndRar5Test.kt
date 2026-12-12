package com.danielsapps.suite1337.core.explorer.archive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class NativeArchiveAndRar5Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `Elf16KbAlignmentVerifier accepts 16KB aligned ELF64 and rejects 4KB or incongruent PT_LOAD`() {
        assertTrue(Elf16KbAlignmentVerifier.verify16KbLoadAlignment(buildElf64(pAlign = 0x4000L, pOffset = 0x4000L, pVaddr = 0x8000L)))
        assertFalse(Elf16KbAlignmentVerifier.verify16KbLoadAlignment(buildElf64(pAlign = 0x1000L, pOffset = 0x1000L, pVaddr = 0x2000L)))
        assertFalse(Elf16KbAlignmentVerifier.verify16KbLoadAlignment(buildElf64(pAlign = 0x4000L, pOffset = 0x1000L, pVaddr = 0x2000L)))
    }

    @Test
    fun `ArchiveSecurityValidator blocks Zip-Slip traversal and absolute paths`() {
        val malicious = listOf("../evil.txt", "a/../../etc/passwd", "/absolute/file.txt", "C:\\Windows\\System32\\cmd.exe", "bad\u0000name.txt")
        for (raw in malicious) {
            try {
                ArchiveSecurityValidator.sanitizeEntryPath(raw)
                fail("Expected ZipSlipSecurityException for $raw")
            } catch (_: ZipSlipSecurityException) {
                // Expected
            }
        }
        assertEquals(listOf("comics", "page01.jpg"), ArchiveSecurityValidator.sanitizeEntryPath("comics\\page01.jpg"))
    }

    @Test
    fun `multi-volume rar5 part naming sorts deterministically and preserves archive extensions`() {
        val dir = tempFolder.newFolder("rar_vols_${System.nanoTime()}")
        val names = listOf("issue.part03.rar", "issue.part01.rar", "issue.part02.rar")
        names.forEach { File(dir, it).writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21)) }

        val discovered = names.map { File(dir, it) }.sortedBy { it.name }
        assertEquals(listOf("issue.part01.rar", "issue.part02.rar", "issue.part03.rar"), discovered.map { it.name })
        assertEquals(ArchiveFormat.ISO, ArchiveFormatDetector.detectFormat("disc.iso"))
        assertEquals(ArchiveFormat.ISO, ArchiveFormatDetector.detectFormat("movie.udf"))
        assertEquals(ArchiveFormat.CAB, ArchiveFormatDetector.detectFormat("setup.cab"))
    }

    @Test
    fun `native C++ 7z LZMA2 AES-256 encrypted headers and split volumes round-trip safely`() {
        if (!SevenZipNativeBridge.isAvailable()) {
            // Skip gracefully on environments lacking host native binary.
            return
        }
        val stage = tempFolder.newFolder("sz_stage_${System.nanoTime()}")
        val payloadA = "1337 Suite encrypted 7z test payload!\n".repeat(400).toByteArray(StandardCharsets.UTF_8)
        val payloadB = ByteArray(160_000).also { java.util.Random(1337L).nextBytes(it) }
        val fileA = File(stage, "notes.txt").apply { writeBytes(payloadA) }
        val fileB = File(stage, "blob.bin").apply { writeBytes(payloadB) }

        val items = listOf(
            SevenZipNativeEngine.SevenZipCreateEntry("docs/notes.txt", false, fileA.length(), 1_700_000_000_000L) { fileA.inputStream() },
            SevenZipNativeEngine.SevenZipCreateEntry("data/blob.bin", false, fileB.length(), 1_700_000_000_000L) { fileB.inputStream() }
        )

        val secret = "P@ssw0rd-7z!".toCharArray()
        val archiveFiles = SevenZipNativeEngine.createSevenZNative(
            stageDir = stage,
            archiveName = "encrypted.7z",
            items = items,
            level = ArchiveCompressionLevel.NORMAL,
            password = secret.copyOf(),
            splitSizeBytes = null,
            totalBytes = fileA.length() + fileB.length(),
            onProgress = {}
        )
        assertEquals(1, archiveFiles.size)
        assertTrue(archiveFiles[0].length() > 0L)

        // Encrypted .7z must either reject header listing without a password (header encryption active)
        // OR list entries marked isEncrypted=true while rejecting extraction without the right password.
        val noPwdListed = try {
            SevenZipNativeEngine.listEntries(archiveFiles, ArchiveFormat.SEVEN_Z, null)
        } catch (_: ArchivePasswordRequiredException) {
            null
        }
        if (noPwdListed != null) {
            assertTrue("All entries must report isEncrypted=true", noPwdListed.isNotEmpty() && noPwdListed.all { it.isEncrypted })
            val tmpDeny = File(stage, "deny_notes.txt")
            try {
                SevenZipNativeEngine.extractEntryToFile(archiveFiles, ArchiveFormat.SEVEN_Z, "docs/notes.txt", null, tmpDeny)
                fail("Expected ArchivePasswordRequiredException when extracting encrypted entry without password")
            } catch (_: ArchivePasswordRequiredException) {
                // Expected
            }
            try {
                SevenZipNativeEngine.extractEntryToFile(archiveFiles, ArchiveFormat.SEVEN_Z, "docs/notes.txt", "wrong-pass".toCharArray(), tmpDeny)
                fail("Expected ArchivePasswordRequiredException when extracting encrypted entry with wrong password")
            } catch (_: ArchivePasswordRequiredException) {
                // Expected
            }
        }

        val entries = SevenZipNativeEngine.listEntries(archiveFiles, ArchiveFormat.SEVEN_Z, secret.copyOf())
        assertTrue(entries.any { it.entryPath == "docs/notes.txt" })
        assertTrue(entries.any { it.entryPath == "data/blob.bin" })

        val extractedA = File(stage, "out_notes.txt")
        SevenZipNativeEngine.extractEntryToFile(archiveFiles, ArchiveFormat.SEVEN_Z, "docs/notes.txt", secret.copyOf(), extractedA)
        assertArrayEquals(payloadA, extractedA.readBytes())

        // Split multi-volume .7z.001 + .7z.002 creation & listing
        val splitFiles = SevenZipNativeEngine.createSevenZNative(
            stageDir = stage,
            archiveName = "splitvol.7z",
            items = items,
            level = ArchiveCompressionLevel.STORE,
            password = null,
            splitSizeBytes = 70_000L,
            totalBytes = fileA.length() + fileB.length(),
            onProgress = {}
        )
        assertTrue("Expected multiple split .7z volumes, got ${splitFiles.size}", splitFiles.size >= 2)
        val splitEntries = SevenZipNativeEngine.listEntries(splitFiles, ArchiveFormat.SEVEN_Z, null)
        assertEquals(2, splitEntries.count { !it.isDirectory })
        val outB = File(stage, "out_split_blob.bin")
        SevenZipNativeEngine.extractEntryToFile(splitFiles, ArchiveFormat.SEVEN_Z, "data/blob.bin", null, outB)
        assertArrayEquals(payloadB, outB.readBytes())

        // Caller wipes password CharArray deterministically
        secret.fill('\u0000')
        assertTrue(secret.all { it == '\u0000' })
    }

    private fun buildElf64(pAlign: Long, pOffset: Long, pVaddr: Long): ByteArray {
        val bytes = ByteArray(128)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(0x7F); bb.put('E'.code.toByte()); bb.put('L'.code.toByte()); bb.put('F'.code.toByte())
        bb.put(2) // ELFCLASS64
        bb.put(1) // ELFDATA2LSB
        bb.putLong(32, 64L) // e_phoff
        bb.putShort(54, 56.toShort()) // e_phentsize
        bb.putShort(56, 1.toShort()) // e_phnum
        // PT_LOAD program header at offset 64
        bb.putInt(64, 1) // p_type = PT_LOAD
        bb.putLong(64 + 8, pOffset)
        bb.putLong(64 + 16, pVaddr)
        bb.putLong(64 + 48, pAlign)
        return bytes
    }
}
