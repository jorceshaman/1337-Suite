package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.BuildConfig
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.engines.ComicAndArchiveTranscoderEngine
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.licenses.bundledLicenses
import com.danielsapps.suite1337.ui.settings.resolveInstalledVersionName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

class LibarchiveRarAndObtainiumReleaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `unrar library is completely absent from runtime classpath and license catalog`() {
        try {
            Class.forName("com.github." + "jun" + "rar.Archive")
            fail("UnRAR-licensed archive library must not be present on the runtime classpath")
        } catch (_: ClassNotFoundException) {
            // Expected
        }
        val legacyToken = "jun" + "rar"
        assertTrue(
            bundledLicenses.none {
                it.name.contains(legacyToken, ignoreCase = true) ||
                    it.noticeText.contains(legacyToken, ignoreCase = true)
            }
        )
        assertTrue(
            bundledLicenses.any {
                it.name.contains("libarchive", ignoreCase = true) &&
                    it.licenseBadge.contains("BSD-2-Clause", ignoreCase = true)
            }
        )
    }

    @Test
    fun `Obtainium SemVer versionName is clean 1_0_0 and BuildConfig BUILD_STAMP_UTC is populated`() {
        assertEquals("1.0.0", BuildConfig.VERSION_NAME)
        assertTrue(BuildConfig.BUILD_STAMP_UTC.isNotBlank())
        assertTrue(
            "Expected yyyy.MM.dd-HHmm UTC stamp, got '${BuildConfig.BUILD_STAMP_UTC}'",
            Regex("""^\d{4}\.\d{2}\.\d{2}-\d{4}$""").matches(BuildConfig.BUILD_STAMP_UTC)
        )
        assertEquals("1.0.0", resolveInstalledVersionName(null))
        assertEquals("1.0.0", resolveInstalledVersionName(""))
        assertEquals("1.0.0", resolveInstalledVersionName("   "))
        assertEquals("2.3.4", resolveInstalledVersionName("2.3.4"))
    }

    @Test
    fun `ArchiveManager routes RAR4 RAR5 and CBR through BSD libarchive and blocks Zip-Slip traversal`() =
        runBlocking {
            assertTrue("Expected BSD libarchive backend to be available on host test runner", LibarchiveNativeBridge.isAvailable())
            val rootDir = tempFolder.newFolder("rar_libarchive_${System.nanoTime()}")
            val outDir = File(rootDir, "out").apply { mkdirs() }
            val stageDir = File(rootDir, "stage").apply { mkdirs() }

            val fs = LocalDirectFileSystem("local_rar", "RAR Test", rootDir)
            val mount = ExplorerMount("local_rar", "RAR Test", "Test", ExplorerProviderType.LOCAL_DIRECT, rootDir.absolutePath, "")
            val manager = ArchiveManager(
                context = null,
                mountRegistry = MountRegistry.forTesting(listOf(mount to fs)),
                explicitStagingRoot = stageDir
            )

            val rar4Payload = "RAR4 page content via BSD libarchive".toByteArray(StandardCharsets.UTF_8)
            val rar4File = File(rootDir, "issue4.cbr").apply {
                writeBytes(buildRar4StoreArchive(listOf("pages/01.txt" to rar4Payload)))
            }
            val rar4Entries = manager.listEntries("local_rar", rar4File.absolutePath, rar4File.name)
            assertEquals(listOf("pages/01.txt"), rar4Entries.map { it.entryPath })
            val rar4Streamed = manager.openEntryInputStream("local_rar", rar4File.absolutePath, rar4File.name, "pages/01.txt")
                .use { it.readBytes() }
            assertArrayEquals(rar4Payload, rar4Streamed)

            val rar5Payload = "RAR5 comic page payload".toByteArray(StandardCharsets.UTF_8)
            val rar5File = File(rootDir, "issue5.rar").apply {
                writeBytes(buildRar5StoreArchive(listOf("ch1/page01.png" to rar5Payload)))
            }
            val rar5Entries = manager.listEntries("local_rar", rar5File.absolutePath, rar5File.name)
            assertEquals(listOf("ch1/page01.png"), rar5Entries.map { it.entryPath })
            val rar5Streamed = manager.openEntryInputStream("local_rar", rar5File.absolutePath, rar5File.name, "ch1/page01.png")
                .use { it.readBytes() }
            assertArrayEquals(rar5Payload, rar5Streamed)

            val extDir = File(outDir, "rar5_ext").apply { mkdirs() }
            manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_rar",
                    archivePath = rar5File.absolutePath,
                    archiveName = rar5File.name,
                    targetMountId = "local_rar",
                    targetParentPath = extDir.absolutePath,
                    extractIntoSubfolder = false
                )
            )
            assertArrayEquals(rar5Payload, File(extDir, "ch1/page01.png").readBytes())

            // Malicious Zip-Slip RAR5 archive must be blocked in both ArchiveManager and Comic transcoder
            val slipFile = File(rootDir, "evil_slip.cbr").apply {
                writeBytes(buildRar5StoreArchive(listOf("../../evil_escape.txt" to "nope".toByteArray(StandardCharsets.UTF_8))))
            }
            val safeTarget = File(outDir, "nested/safe").apply { mkdirs() }
            var caughtExtractSlip = false
            try {
                manager.extractArchive(
                    ArchiveExtractRequest(
                        archiveMountId = "local_rar",
                        archivePath = slipFile.absolutePath,
                        archiveName = slipFile.name,
                        targetMountId = "local_rar",
                        targetParentPath = safeTarget.absolutePath,
                        extractIntoSubfolder = false
                    )
                )
            } catch (_: ZipSlipSecurityException) {
                caughtExtractSlip = true
            }
            assertTrue("Expected ZipSlipSecurityException from ArchiveManager RAR5 extraction", caughtExtractSlip)
            assertFalse(File(outDir, "evil_escape.txt").exists())

            var caughtComicSlip = false
            try {
                ComicAndArchiveTranscoderEngine.repackComicToCbz(
                    context = null,
                    sourceFile = slipFile,
                    sourceExt = "cbr",
                    options = ConversionOptions(),
                    outputFile = File(outDir, "blocked.cbz"),
                    scratchDir = stageDir
                )
            } catch (_: ZipSlipSecurityException) {
                caughtComicSlip = true
            }
            assertTrue("Expected ZipSlipSecurityException from ComicAndArchiveTranscoderEngine .cbr repack", caughtComicSlip)
        }

    @Test
    fun `encrypted and corrupt RAR headers map to clean UserFriendlyErrorMapper messages`() {
        val dir = tempFolder.newFolder("rar_errors_${System.nanoTime()}")

        val corruptFile = File(dir, "corrupt.rar").apply {
            writeBytes("not a valid rar archive header!!".toByteArray(StandardCharsets.UTF_8))
        }
        try {
            LibarchiveNativeBridge.listEntries(listOf(corruptFile), null)
            fail("Expected ArchiveCorruptException for corrupt RAR data")
        } catch (err: ArchiveCorruptException) {
            assertEquals(UiText.StringResource(R.string.error_archive_corrupt), UserFriendlyErrorMapper.map(err))
        }

        val allZeroFile = File(dir, "zeroed.cbr").apply { writeBytes(ByteArray(2048)) }
        try {
            LibarchiveNativeBridge.listEntries(listOf(allZeroFile), null)
            fail("Expected ArchiveCorruptException for all-zero archive header")
        } catch (err: ArchiveCorruptException) {
            assertEquals(UiText.StringResource(R.string.error_archive_corrupt), UserFriendlyErrorMapper.map(err))
        }

        // RAR4 archive with MHD_PASSWORD (0x0080) encrypted header flag
        val encRar4 = File(dir, "enc_hdr4.rar").apply {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
            val mainHead = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0)
                put(0x73.toByte())
                putShort(0x0080.toShort()) // MHD_PASSWORD
                putShort(13)
                putShort(0)
                putInt(0)
            }.array()
            writeHeaderCrc16(mainHead)
            out.write(mainHead)
            writeBytes(out.toByteArray())
        }
        try {
            LibarchiveNativeBridge.listEntries(listOf(encRar4), null)
            fail("Expected ArchivePasswordRequiredException for encrypted RAR4 header")
        } catch (err: ArchivePasswordRequiredException) {
            assertEquals(UiText.StringResource(R.string.error_archive_password_required), UserFriendlyErrorMapper.map(err))
        }

        // RAR5 archive with encryption header block (type = 4)
        val encRar5 = File(dir, "enc_hdr5.rar").apply {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))
            val body = ByteArrayOutputStream().apply {
                writeVint(this, 4L) // CRYPT header
                writeVint(this, 0L)
                writeVint(this, 0L)
            }.toByteArray()
            writeRar5Block(out, body, null)
            writeBytes(out.toByteArray())
        }
        try {
            LibarchiveNativeBridge.listEntries(listOf(encRar5), null)
            fail("Expected ArchivePasswordRequiredException for encrypted RAR5 header")
        } catch (err: ArchivePasswordRequiredException) {
            assertEquals(UiText.StringResource(R.string.error_archive_password_required), UserFriendlyErrorMapper.map(err))
        }
    }

    private fun buildRar4StoreArchive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        val mainHead = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); put(0x73.toByte()); putShort(0); putShort(13); putShort(0); putInt(0)
        }.array()
        writeHeaderCrc16(mainHead)
        out.write(mainHead)
        for ((name, data) in entries) {
            val nameBytes = name.replace('\\', '/').toByteArray(Charsets.UTF_8)
            val headerSize = 32 + nameBytes.size
            val dataCrc = CRC32().apply { update(data) }.value.toInt()
            val fh = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0); put(0x74.toByte()); putShort(0x8000.toShort()); putShort(headerSize.toShort())
                putInt(data.size); putInt(data.size); put(3.toByte()); putInt(dataCrc); putInt(0x54210000)
                put(20.toByte()); put(0x30.toByte()); putShort(nameBytes.size.toShort()); putInt(0x20); put(nameBytes)
            }.array()
            writeHeaderCrc16(fh)
            out.write(fh)
            out.write(data)
        }
        val endHead = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0); put(0x7B.toByte()); putShort(0x4000.toShort()); putShort(7)
        }.array()
        writeHeaderCrc16(endHead)
        out.write(endHead)
        return out.toByteArray()
    }

    private fun buildRar5StoreArchive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))
        writeRar5Block(out, ByteArrayOutputStream().apply {
            writeVint(this, 1L); writeVint(this, 0L); writeVint(this, 0L)
        }.toByteArray(), null)
        for ((name, payload) in entries) {
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            val dataCrc = CRC32().apply { update(payload) }.value
            val body = ByteArrayOutputStream().apply {
                writeVint(this, 2L); writeVint(this, 0x02L); writeVint(this, payload.size.toLong())
                writeVint(this, 0x04L); writeVint(this, payload.size.toLong()); writeVint(this, 0x20L)
                writeLeInt32(this, dataCrc); writeVint(this, 0L); writeVint(this, 0L)
                writeVint(this, nameBytes.size.toLong()); write(nameBytes)
            }.toByteArray()
            writeRar5Block(out, body, payload)
        }
        writeRar5Block(out, ByteArrayOutputStream().apply {
            writeVint(this, 5L); writeVint(this, 0L); writeVint(this, 0L)
        }.toByteArray(), null)
        return out.toByteArray()
    }

    private fun writeHeaderCrc16(block: ByteArray) {
        val crc = CRC32().apply { update(block, 2, block.size - 2) }.value.toInt() and 0xFFFF
        block[0] = (crc and 0xFF).toByte()
        block[1] = ((crc ushr 8) and 0xFF).toByte()
    }

    private fun writeRar5Block(out: ByteArrayOutputStream, body: ByteArray, data: ByteArray?) {
        val sizeAndBody = ByteArrayOutputStream().apply {
            writeVint(this, body.size.toLong())
            write(body)
        }.toByteArray()
        writeLeInt32(out, CRC32().apply { update(sizeAndBody) }.value)
        out.write(sizeAndBody)
        if (data != null) out.write(data)
    }

    private fun writeVint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        do {
            var b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) b = b or 0x80
            out.write(b)
        } while (v != 0L)
    }

    private fun writeLeInt32(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 24) and 0xFFL).toInt())
    }
}
