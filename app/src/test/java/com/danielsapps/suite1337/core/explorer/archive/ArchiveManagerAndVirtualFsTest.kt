package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveManagerAndVirtualFsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun setupWorkspace(
        spaceChecker: ArchiveSpaceChecker = ArchiveSpaceChecker()
    ): TestWorkspace {
        val srcDir = tempFolder.newFolder("src_${System.nanoTime()}")
        val outDir = tempFolder.newFolder("out_${System.nanoTime()}")
        val extDir = tempFolder.newFolder("ext_${System.nanoTime()}")
        val stageDir = tempFolder.newFolder("stage_${System.nanoTime()}")

        val srcFs = LocalDirectFileSystem("local_src", "Source", srcDir)
        val outFs = LocalDirectFileSystem("local_out", "Archives", outDir)
        val extFs = LocalDirectFileSystem("local_ext", "Extracted", extDir)

        val mounts = listOf(
            ExplorerMount("local_src", "Source", "Test", ExplorerProviderType.LOCAL_DIRECT, srcFs.rootPath, ""),
            ExplorerMount("local_out", "Archives", "Test", ExplorerProviderType.LOCAL_DIRECT, outFs.rootPath, ""),
            ExplorerMount("local_ext", "Extracted", "Test", ExplorerProviderType.LOCAL_DIRECT, extFs.rootPath, "")
        )
        val registry = MountRegistry.forTesting(
            mounts.zip(listOf(srcFs, outFs, extFs))
        )
        val manager = ArchiveManager(
            context = null,
            mountRegistry = registry,
            spaceChecker = spaceChecker,
            explicitStagingRoot = stageDir
        )
        return TestWorkspace(srcDir, outDir, extDir, stageDir, srcFs, outFs, extFs, registry, manager)
    }

    private fun seedDirectoryTree(srcDir: File): Map<String, ByteArray> {
        val docs = File(srcDir, "docs").apply { mkdirs() }
        val media = File(srcDir, "bin/sub").apply { mkdirs() }
        val readmeBytes = "# 1337 Suite\nVirtual Archive Test\n".toByteArray(Charsets.UTF_8)
        val notesBytes = "Line A\nLine B\n".repeat(120).toByteArray(Charsets.UTF_8)
        val binBytes = ByteArray(140 * 1024).also { Random(1337L).nextBytes(it) }

        File(docs, "readme.md").writeBytes(readmeBytes)
        File(docs, "notes.txt").writeBytes(notesBytes)
        File(media, "payload.bin").writeBytes(binBytes)

        return mapOf(
            "docs/readme.md" to readmeBytes,
            "docs/notes.txt" to notesBytes,
            "bin/sub/payload.bin" to binBytes
        )
    }

    private fun browseAndVerifyVirtualFs(
        ws: TestWorkspace,
        archiveNode: ExplorerNode,
        expectedFiles: Map<String, ByteArray>
    ) = runBlocking {
        val vfsMount = ws.registry.mountVirtualArchive(archiveNode, ws.manager)
        val vfs = ws.registry.getVirtualArchiveFileSystem(vfsMount.mountId)
        assertNotNull(vfs)
        vfs!!

        val rootEntries = vfs.listDirectory("/", includeHidden = true)
        assertTrue(rootEntries.isNotEmpty())

        // Verify read-only guard on virtual archive FS
        var writeBlocked = false
        try {
            vfs.openOutputStream("/readonly.txt", append = false).close()
        } catch (_: IOException) {
            writeBlocked = true
        }
        assertTrue("Virtual archive FS must refuse writes", writeBlocked)

        for ((relPath, expectedBytes) in expectedFiles) {
            val virtualPath = "/$relPath"
            vfs.openInputStream(virtualPath).use { input ->
                assertArrayEquals("Stream mismatch for $relPath", expectedBytes, input.readBytes())
            }
            if (expectedBytes.size >= 16) {
                vfs.openRandomAccess(virtualPath).use { raf ->
                    assertEquals(expectedBytes.size.toLong(), raf.length)
                    raf.seek(8L)
                    val slice = ByteArray(8)
                    val r = raf.read(slice, 0, slice.size)
                    assertEquals(8, r)
                    assertArrayEquals(expectedBytes.copyOfRange(8, 16), slice)
                }
            }
        }

        assertTrue(ws.registry.unmountVirtualArchive(vfsMount.mountId))
    }

    @Test
    fun `zip round-trip covers standard, AES-256 encrypted, split z01, and split zip-001`() = runBlocking {
        val ws = setupWorkspace()
        val sampleParent = File(ws.srcDir, "bundle").apply { mkdirs() }
        val expected = seedDirectoryTree(sampleParent)
        val sourceRef = ArchiveSourceRef(
            mountId = "local_src",
            path = sampleParent.absolutePath,
            name = sampleParent.name,
            isDirectory = true
        )
        val prefixedExpected = expected.mapKeys { (k, _) -> "bundle/$k" }

        // 1. Standard ZIP create + inline browse + extract
        val stdRes = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "bundle_std.zip",
                format = ArchiveFormat.ZIP,
                compressionLevel = ArchiveCompressionLevel.NORMAL
            )
        )
        val stdNode = ws.outFs.stat(stdRes.primaryOutputPath)!!
        browseAndVerifyVirtualFs(ws, stdNode, prefixedExpected)

        val stdOutDir = File(ws.extDir, "std").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = stdNode.path,
                archiveName = stdNode.name,
                targetMountId = "local_ext",
                targetParentPath = stdOutDir.absolutePath,
                extractIntoSubfolder = true
            )
        )
        prefixedExpected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(stdOutDir, "bundle_std/$rel").readBytes())
        }

        // 2. AES-256 encrypted ZIP
        val aesKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        ws.manager.passwordStore.putPassword(aesKey, "ZipAes256!#".toCharArray())
        val aesRes = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "bundle_aes.zip",
                format = ArchiveFormat.ZIP,
                passwordSessionKey = aesKey
            )
        )
        val aesNode = ws.outFs.stat(aesRes.primaryOutputPath)!!

        // Opening entry without password must raise ArchivePasswordRequiredException
        var missingPwdCaught = false
        try {
            ws.manager.openEntryInputStream("local_out", aesNode.path, aesNode.name, "bundle/docs/readme.md").use {
                it.readBytes()
            }
        } catch (_: ArchivePasswordRequiredException) {
            missingPwdCaught = true
        }
        assertTrue("Encrypted ZIP must require password", missingPwdCaught)

        // With wrong password -> wrongPassword == true
        val wrongKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        ws.manager.passwordStore.putPassword(wrongKey, "WrongPass".toCharArray())
        var wrongPwdFlag = false
        try {
            ws.manager.openEntryInputStream(
                "local_out",
                aesNode.path,
                aesNode.name,
                "bundle/docs/readme.md",
                passwordSessionKey = wrongKey
            ).use { it.readBytes() }
        } catch (e: ArchivePasswordRequiredException) {
            wrongPwdFlag = e.wrongPassword
        }
        assertTrue("Wrong ZIP password must set wrongPassword=true", wrongPwdFlag)

        // Put real password under virtual archive key -> inline browse & extract succeed
        ws.manager.passwordStore.putPassword(
            ArchiveSessionPasswordStore.archiveKey("local_out", aesNode.path),
            "ZipAes256!#".toCharArray()
        )
        browseAndVerifyVirtualFs(ws, aesNode, prefixedExpected)
        val aesOutDir = File(ws.extDir, "aes").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = aesNode.path,
                archiveName = aesNode.name,
                targetMountId = "local_ext",
                targetParentPath = aesOutDir.absolutePath,
                extractIntoSubfolder = false
            )
        )
        prefixedExpected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(aesOutDir, rel).readBytes())
        }

        // 3. Multi-part Split ZIP (.z01 + .zip)
        val splitRes = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "bundle_split.zip",
                format = ArchiveFormat.ZIP,
                compressionLevel = ArchiveCompressionLevel.STORE,
                splitVolumeSizeBytes = 65_536L
            )
        )
        val z01File = File(ws.outDir, "bundle_split.z01")
        assertTrue("Split .z01 volume must be created alongside .zip", z01File.exists())
        val splitNode = ws.outFs.stat(splitRes.primaryOutputPath)!!
        browseAndVerifyVirtualFs(ws, splitNode, prefixedExpected)
        val splitOutDir = File(ws.extDir, "z01_out").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = splitNode.path,
                archiveName = splitNode.name,
                targetMountId = "local_ext",
                targetParentPath = splitOutDir.absolutePath,
                extractIntoSubfolder = false
            )
        )
        prefixedExpected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(splitOutDir, rel).readBytes())
        }

        // 4. Numbered Split ZIP (.zip.001, .zip.002)
        val stdBytes = File(stdRes.primaryOutputPath).readBytes()
        assertTrue(stdBytes.size > 90_000)
        val half = stdBytes.size / 2
        val part1 = File(ws.outDir, "numbered.zip.001").apply { writeBytes(stdBytes.copyOfRange(0, half)) }
        File(ws.outDir, "numbered.zip.002").apply { writeBytes(stdBytes.copyOfRange(half, stdBytes.size)) }
        val numNode = ws.outFs.stat(part1.absolutePath)!!
        browseAndVerifyVirtualFs(ws, numNode, prefixedExpected)
        val numOutDir = File(ws.extDir, "zip001_out").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = numNode.path,
                archiveName = numNode.name,
                targetMountId = "local_ext",
                targetParentPath = numOutDir.absolutePath,
                extractIntoSubfolder = false
            )
        )
        prefixedExpected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(numOutDir, rel).readBytes())
        }
    }

    @Test
    fun `7z round-trip covers LZMA2, AES-256 encrypted, and 7z-001 split multi-volume`() = runBlocking {
        val ws = setupWorkspace()
        val sampleParent = File(ws.srcDir, "pack7z").apply { mkdirs() }
        val expected = seedDirectoryTree(sampleParent)
        val sourceRef = ArchiveSourceRef(
            mountId = "local_src",
            path = sampleParent.absolutePath,
            name = sampleParent.name,
            isDirectory = true
        )
        val prefixedExpected = expected.mapKeys { (k, _) -> "pack7z/$k" }

        // 1. Standard 7z
        val res7z = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "pack.7z",
                format = ArchiveFormat.SEVEN_Z,
                compressionLevel = ArchiveCompressionLevel.FAST
            )
        )
        val node7z = ws.outFs.stat(res7z.primaryOutputPath)!!
        browseAndVerifyVirtualFs(ws, node7z, prefixedExpected)

        // 2. AES-256 encrypted 7z
        val pwdKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        ws.manager.passwordStore.putPassword(pwdKey, "7zAesSecret99".toCharArray())
        val encRes = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "secret.7z",
                format = ArchiveFormat.SEVEN_Z,
                compressionLevel = ArchiveCompressionLevel.STORE,
                passwordSessionKey = pwdKey
            )
        )
        val encNode = ws.outFs.stat(encRes.primaryOutputPath)!!
        val encListing = ws.manager.listEntries("local_out", encNode.path, encNode.name)
        assertTrue("Encrypted 7z entries must report isEncrypted=true", encListing.any { it.isEncrypted })

        var required = false
        try {
            ws.manager.openEntryInputStream("local_out", encNode.path, encNode.name, "pack7z/docs/readme.md").use {
                it.readBytes()
            }
        } catch (_: ArchivePasswordRequiredException) {
            required = true
        }
        assertTrue("Encrypted 7z must raise ArchivePasswordRequiredException without password", required)

        val wrong7zKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        ws.manager.passwordStore.putPassword(wrong7zKey, "Wrong7zPass".toCharArray())
        val wrong7zDir = File(ws.extDir, "wrong_7z").apply { mkdirs() }
        var wrong7zCaught = false
        try {
            ws.manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_out",
                    archivePath = encNode.path,
                    archiveName = encNode.name,
                    targetMountId = "local_ext",
                    targetParentPath = wrong7zDir.absolutePath,
                    extractIntoSubfolder = false,
                    passwordSessionKey = wrong7zKey
                )
            )
        } catch (e: ArchivePasswordRequiredException) {
            wrong7zCaught = e.wrongPassword
        }
        assertTrue("Wrong 7z password must raise ArchivePasswordRequiredException(wrongPassword=true)", wrong7zCaught)

        ws.manager.passwordStore.putPassword(
            ArchiveSessionPasswordStore.archiveKey("local_out", encNode.path),
            "7zAesSecret99".toCharArray()
        )
        browseAndVerifyVirtualFs(ws, encNode, prefixedExpected)

        // 3. Split .7z.001 / .7z.002
        val splitRes = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(sourceRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "splitvol.7z",
                format = ArchiveFormat.SEVEN_Z,
                compressionLevel = ArchiveCompressionLevel.STORE,
                splitVolumeSizeBytes = 65_536L
            )
        )
        assertTrue(File(ws.outDir, "splitvol.7z.001").exists())
        assertTrue(File(ws.outDir, "splitvol.7z.002").exists())
        val splitNode = ws.outFs.stat(splitRes.primaryOutputPath)!!
        browseAndVerifyVirtualFs(ws, splitNode, prefixedExpected)

        val splitExtDir = File(ws.extDir, "ext_7z_split").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = splitNode.path,
                archiveName = splitNode.name,
                targetMountId = "local_ext",
                targetParentPath = splitExtDir.absolutePath,
                extractIntoSubfolder = false
            )
        )
        prefixedExpected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(splitExtDir, rel).readBytes())
        }
    }

    @Test
    fun `TAR and TAR+GZ-BZ2-XZ-ZST and single-stream GZ-BZ2-XZ-ZSTD round-trips succeed`() = runBlocking {
        val ws = setupWorkspace()
        val treeDir = File(ws.srcDir, "tardata").apply { mkdirs() }
        val expectedTree = seedDirectoryTree(treeDir).mapKeys { (k, _) -> "tardata/$k" }
        val dirSource = ArchiveSourceRef("local_src", treeDir.absolutePath, treeDir.name, isDirectory = true)

        val tarFormats = listOf(
            ArchiveFormat.TAR to "arc.tar",
            ArchiveFormat.TAR_GZ to "arc.tar.gz",
            ArchiveFormat.TAR_BZ2 to "arc.tar.bz2",
            ArchiveFormat.TAR_XZ to "arc.tar.xz",
            ArchiveFormat.TAR_ZST to "arc.tar.zst"
        )
        for ((format, fileName) in tarFormats) {
            val res = ws.manager.createArchive(
                ArchiveCreateRequest(
                    sources = listOf(dirSource),
                    targetMountId = "local_out",
                    targetParentPath = ws.outDir.absolutePath,
                    archiveFileName = fileName,
                    format = format,
                    compressionLevel = ArchiveCompressionLevel.FAST
                )
            )
            val arcNode = ws.outFs.stat(res.primaryOutputPath)!!
            browseAndVerifyVirtualFs(ws, arcNode, expectedTree)

            val extSub = File(ws.extDir, format.id).apply { mkdirs() }
            ws.manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_out",
                    archivePath = arcNode.path,
                    archiveName = arcNode.name,
                    targetMountId = "local_ext",
                    targetParentPath = extSub.absolutePath,
                    extractIntoSubfolder = false
                )
            )
            expectedTree.forEach { (rel, bytes) ->
                assertArrayEquals("Mismatch for $format/$rel", bytes, File(extSub, rel).readBytes())
            }
        }

        // Single-stream compressors (GZ, BZ2, XZ, ZSTD)
        val singleFile = File(ws.srcDir, "sensor_dump.log")
        val singleBytes = "2026-06-01|OK|temp=41.5\n".repeat(1200).toByteArray(Charsets.UTF_8)
        singleFile.writeBytes(singleBytes)
        val fileRef = ArchiveSourceRef("local_src", singleFile.absolutePath, singleFile.name, isDirectory = false)

        val streamFormats = listOf(
            ArchiveFormat.GZ to "sensor_dump.log.gz",
            ArchiveFormat.BZ2 to "sensor_dump.log.bz2",
            ArchiveFormat.XZ to "sensor_dump.log.xz",
            ArchiveFormat.ZSTD to "sensor_dump.log.zst"
        )
        for ((format, fileName) in streamFormats) {
            val res = ws.manager.createArchive(
                ArchiveCreateRequest(
                    sources = listOf(fileRef),
                    targetMountId = "local_out",
                    targetParentPath = ws.outDir.absolutePath,
                    archiveFileName = fileName,
                    format = format,
                    compressionLevel = ArchiveCompressionLevel.FAST
                )
            )
            val arcNode = ws.outFs.stat(res.primaryOutputPath)!!
            browseAndVerifyVirtualFs(ws, arcNode, mapOf("sensor_dump.log" to singleBytes))

            val extSub = File(ws.extDir, "single_${format.id}").apply { mkdirs() }
            ws.manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_out",
                    archivePath = arcNode.path,
                    archiveName = arcNode.name,
                    targetMountId = "local_ext",
                    targetParentPath = extSub.absolutePath,
                    extractIntoSubfolder = false
                )
            )
            assertArrayEquals(singleBytes, File(extSub, "sensor_dump.log").readBytes())
        }
    }

    @Test
    fun `RAR4 inline browsing single-entry streaming and extraction via BSD libarchive succeed cleanly`() = runBlocking {
        val ws = setupWorkspace()
        val helloBytes = "Hello from RAR4 inline viewer!".toByteArray(Charsets.UTF_8)
        val nestedBytes = "Nested RAR payload 1234567890\n".repeat(20).toByteArray(Charsets.UTF_8)

        val rarFile = File(ws.outDir, "sample.rar")
        rarFile.writeBytes(
            buildMinimalStoredRar4(
                listOf(
                    "hello.txt" to helloBytes,
                    "nested/info.txt" to nestedBytes
                )
            )
        )
        val rarNode = ws.outFs.stat(rarFile.absolutePath)!!
        val expected = mapOf(
            "hello.txt" to helloBytes,
            "nested/info.txt" to nestedBytes
        )
        browseAndVerifyVirtualFs(ws, rarNode, expected)

        val rarExtDir = File(ws.extDir, "rar_out").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = rarNode.path,
                archiveName = rarNode.name,
                targetMountId = "local_ext",
                targetParentPath = rarExtDir.absolutePath,
                extractIntoSubfolder = false
            )
        )
        expected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(rarExtDir, rel).readBytes())
        }
    }

    @Test
    fun `Zip-Slip traversal paths are rejected in validator and during extraction`() = runBlocking {
        val ws = setupWorkspace()

        listOf(
            "../escape.txt",
            "../../outside.txt",
            "sub/../../escape.txt",
            "/etc/passwd",
            "C:\\Windows\\system.ini",
            "bad\u0000name.txt"
        ).forEach { unsafe ->
            var caught = false
            try {
                ArchiveSecurityValidator.sanitizeEntryPath(unsafe)
            } catch (_: ZipSlipSecurityException) {
                caught = true
            }
            assertTrue("Expected ZipSlipSecurityException for $unsafe", caught)
        }

        // Write raw malicious ZIP with "../../evil.txt"
        val evilZip = File(ws.outDir, "evil_slip.zip")
        ZipOutputStream(evilZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../../evil_escaped.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
        }
        val evilNode = ws.outFs.stat(evilZip.absolutePath)!!
        val targetSub = File(ws.extDir, "nested/target").apply { mkdirs() }
        var slipped = false
        try {
            ws.manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_out",
                    archivePath = evilNode.path,
                    archiveName = evilNode.name,
                    targetMountId = "local_ext",
                    targetParentPath = targetSub.absolutePath,
                    extractIntoSubfolder = false
                )
            )
        } catch (_: ZipSlipSecurityException) {
            slipped = true
        }
        assertTrue("Zip-Slip ZIP extraction must fail with ZipSlipSecurityException", slipped)
        assertFalse(File(ws.extDir, "evil_escaped.txt").exists())
    }

    @Test
    fun `StatFs preflight check, progress updates, and cancellation behave deterministically`() = runBlocking {
        // 1. Insufficient free space preflight error
        val tinySpaceWs = setupWorkspace(
            spaceChecker = ArchiveSpaceChecker(availableBytesOverride = { _, _ -> 64L })
        )
        val payloadFile = File(tinySpaceWs.srcDir, "large_enough.bin").apply {
            writeBytes(ByteArray(16_384) { 0x42 })
        }
        var spaceErrorCaught = false
        try {
            tinySpaceWs.manager.createArchive(
                ArchiveCreateRequest(
                    sources = listOf(ArchiveSourceRef("local_src", payloadFile.absolutePath, payloadFile.name, false)),
                    targetMountId = "local_out",
                    targetParentPath = tinySpaceWs.outDir.absolutePath,
                    archiveFileName = "wont_fit.zip",
                    format = ArchiveFormat.ZIP
                )
            )
        } catch (e: ArchiveInsufficientSpaceException) {
            spaceErrorCaught = e.availableBytes == 64L && e.requiredBytes > 64L
        }
        assertTrue("Expected ArchiveInsufficientSpaceException", spaceErrorCaught)

        // 2. Progress reporting + mid-run cancellation
        val ws = setupWorkspace()
        val dir = File(ws.srcDir, "many").apply { mkdirs() }
        val expected = seedDirectoryTree(dir)
        val srcRef = ArchiveSourceRef("local_src", dir.absolutePath, dir.name, true)
        val created = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(srcRef),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "progress_test.zip",
                format = ArchiveFormat.ZIP
            )
        )
        val arcNode = ws.outFs.stat(created.primaryOutputPath)!!
        val seenPercents = mutableListOf<Int>()
        val extTarget = File(ws.extDir, "prog").apply { mkdirs() }
        ws.manager.extractArchive(
            ArchiveExtractRequest(
                archiveMountId = "local_out",
                archivePath = arcNode.path,
                archiveName = arcNode.name,
                targetMountId = "local_ext",
                targetParentPath = extTarget.absolutePath,
                extractIntoSubfolder = false
            )
        ) { prog ->
            seenPercents += prog.percent
        }
        assertTrue("Expected progress updates during extraction", seenPercents.isNotEmpty())
        assertTrue(seenPercents.zipWithNext().all { (a, b) -> b >= a })
        expected.forEach { (rel, bytes) ->
            assertArrayEquals(bytes, File(extTarget, "many/$rel").readBytes())
        }

        // Verify cancellation inside progress callback
        val cancelDir = File(ws.extDir, "cancelled").apply { mkdirs() }
        var cancelled = false
        try {
            ws.manager.extractArchive(
                ArchiveExtractRequest(
                    archiveMountId = "local_out",
                    archivePath = arcNode.path,
                    archiveName = arcNode.name,
                    targetMountId = "local_ext",
                    targetParentPath = cancelDir.absolutePath,
                    extractIntoSubfolder = false
                )
            ) {
                throw CancellationException("User cancelled extraction")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    private fun buildMinimalStoredRar4(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        // RAR4 signature mark header (7 bytes)
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))

        // Main Archive Header (13 bytes)
        val mainHead = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0) // placeholder CRC
            put(0x73.toByte()) // MAIN_HEAD
            putShort(0) // flags
            putShort(13) // headerSize
            putShort(0) // highPosAV
            putInt(0) // posAV
        }.array()
        writeHeaderCrc16(mainHead)
        out.write(mainHead)

        // File headers + raw uncompressed data (method 0x30 STORE)
        for ((name, data) in entries) {
            val nameBytes = name.replace('\\', '/').toByteArray(Charsets.UTF_8)
            val headerSize = 32 + nameBytes.size
            val dataCrc = CRC32().apply { update(data) }.value.toInt()
            val fh = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0) // placeholder CRC
                put(0x74.toByte()) // FILE_HEAD
                putShort(0x8000.toShort()) // LONG_BLOCK flag
                putShort(headerSize.toShort())
                putInt(data.size) // packSize
                putInt(data.size) // unpSize
                put(3.toByte()) // HostOS: UNIX
                putInt(dataCrc) // fileCRC
                putInt(0x54210000) // DOS timestamp
                put(20.toByte()) // unpVersion 2.0
                put(0x30.toByte()) // method STORE (0x30)
                putShort(nameBytes.size.toShort())
                putInt(0x20) // regular file attribute
                put(nameBytes)
            }.array()
            writeHeaderCrc16(fh)
            out.write(fh)
            out.write(data)
        }

        // End of Archive Header (7 bytes)
        val endHead = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0)
            put(0x7B.toByte()) // ENDARC_HEAD
            putShort(0x4000.toShort()) // SKIP_IF_UNKNOWN
            putShort(7)
        }.array()
        writeHeaderCrc16(endHead)
        out.write(endHead)

        return out.toByteArray()
    }

    private fun writeHeaderCrc16(block: ByteArray) {
        val crc = CRC32().apply { update(block, 2, block.size - 2) }.value.toInt() and 0xFFFF
        block[0] = (crc and 0xFF).toByte()
        block[1] = ((crc ushr 8) and 0xFF).toByte()
    }

    private data class TestWorkspace(
        val srcDir: File,
        val outDir: File,
        val extDir: File,
        val stageDir: File,
        val srcFs: LocalDirectFileSystem,
        val outFs: LocalDirectFileSystem,
        val extFs: LocalDirectFileSystem,
        val registry: MountRegistry,
        val manager: ArchiveManager
    )

    @Test
    fun `openDecompressorStream closes raw input stream when GZIP header is corrupt`() {
        val ws = setupWorkspace()
        var closed = false
        val trackingCorruptStream = object : java.io.ByteArrayInputStream(byteArrayOf(0x00, 0x01, 0x02, 0x03)) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        var threw = false
        try {
            ws.manager.openDecompressorStream(trackingCorruptStream, ArchiveFormat.GZ)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Expected IOException for corrupt GZIP header", threw)
        assertTrue("Expected raw InputStream to be closed on decompressor init failure", closed)
    }

    @Test
    fun `LazyVolumeStreamEnumeration opens subsequent archive volumes only when prior volume hits EOF`() {
        val openedOrder = mutableListOf<Int>()
        val payloads = listOf(
            "part0_".toByteArray(Charsets.UTF_8),
            "part1".toByteArray(Charsets.UTF_8)
        )
        val seq = java.io.SequenceInputStream(
            ArchiveManager.LazyVolumeStreamEnumeration(payloads.size) { idx ->
                openedOrder += idx
                java.io.ByteArrayInputStream(payloads[idx])
            }
        )
        // SequenceInputStream eagerly calls nextElement() once during construction for index 0,
        // but volume 1 must remain unopened until volume 0 is fully consumed.
        assertEquals(listOf(0), openedOrder)
        val combined = seq.use { it.readBytes() }
        assertEquals("part0_part1", combined.toString(Charsets.UTF_8))
        assertEquals(listOf(0, 1), openedOrder)
    }

    @Test
    fun `createArchive on non-local mount cleans partial temp upload and leaves existing archive untouched on failure`() =
        runBlocking {
            val ws = setupWorkspace()
            val payloadFile = File(ws.srcDir, "note.txt").apply {
                writeText("Archive upload atomic safety payload")
            }
            val destFile = File(ws.outDir, "existing.zip")
            val originalArchiveBytes = byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18) { 0x11 }
            destFile.writeBytes(originalArchiveBytes)

            val uploadedPaths = mutableListOf<String>()
            val failingRemoteOutFs = object : com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem by ws.outFs {
                override val providerType: ExplorerProviderType
                    get() = ExplorerProviderType.WEBDAV

                override suspend fun openOutputStream(
                    path: String,
                    mimeType: String,
                    append: Boolean
                ): java.io.OutputStream {
                    uploadedPaths += path
                    val underlying = ws.outFs.openOutputStream(path, mimeType, append)
                    return object : java.io.OutputStream() {
                        private var bytesWritten = 0
                        override fun write(b: Int) {
                            if (bytesWritten >= 8) throw IOException("Simulated remote upload drop")
                            underlying.write(b)
                            bytesWritten++
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (bytesWritten >= 8) throw IOException("Simulated remote upload drop")
                            val chunk = minOf(len, 8 - bytesWritten)
                            underlying.write(b, off, chunk)
                            bytesWritten += chunk
                            if (chunk < len) {
                                throw IOException("Simulated remote upload drop")
                            }
                        }

                        override fun close() = underlying.close()
                    }
                }
            }

            val remoteMount = ExplorerMount(
                "remote_out",
                "Remote WebDAV",
                "Test",
                ExplorerProviderType.WEBDAV,
                ws.outDir.absolutePath,
                ""
            )
            val registry = MountRegistry.forTesting(
                listOf(
                    ExplorerMount(
                        "local_src",
                        "Sources",
                        "Test",
                        ExplorerProviderType.LOCAL_DIRECT,
                        ws.srcFs.rootPath,
                        ""
                    ) to ws.srcFs,
                    remoteMount to failingRemoteOutFs
                )
            )
            val manager = ArchiveManager(
                context = null,
                mountRegistry = registry,
                explicitStagingRoot = ws.stageDir
            )

            var threw = false
            try {
                manager.createArchive(
                    ArchiveCreateRequest(
                        sources = listOf(
                            ArchiveSourceRef(
                                mountId = "local_src",
                                path = payloadFile.absolutePath,
                                name = payloadFile.name,
                                isDirectory = false
                            )
                        ),
                        targetMountId = "remote_out",
                        targetParentPath = ws.outDir.absolutePath,
                        archiveFileName = "existing.zip",
                        format = ArchiveFormat.ZIP
                    )
                )
            } catch (_: IOException) {
                threw = true
            }

            assertTrue("Expected createArchive to throw IOException on partial upload failure", threw)
            assertTrue(
                "Expected upload to stage via .arc_ temp file, got $uploadedPaths",
                uploadedPaths.any { File(it).name.startsWith(".arc_") }
            )
            assertArrayEquals(
                "Original remote archive must remain untouched on failed temp upload",
                originalArchiveBytes,
                destFile.readBytes()
            )
            val leftoverArcTemps = ws.outDir.listFiles()?.filter { it.name.startsWith(".arc_") }.orEmpty()
            assertTrue("Expected failed .arc_ temp file to be deleted: $leftoverArcTemps", leftoverArcTemps.isEmpty())
        }

    @Test
    fun `openEntryInputStream on non-local mount cleans up zip_open staging dir on close`() = runBlocking {
        val ws = setupWorkspace()
        val payload = File(ws.srcDir, "hello.txt").apply { writeText("Staged ZIP Entry Check") }
        val created = ws.manager.createArchive(
            ArchiveCreateRequest(
                sources = listOf(ArchiveSourceRef("local_src", payload.absolutePath, payload.name, false)),
                targetMountId = "local_out",
                targetParentPath = ws.outDir.absolutePath,
                archiveFileName = "staged_read.zip",
                format = ArchiveFormat.ZIP
            )
        )
        val remoteFs = object : com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem by ws.outFs {
            override val providerType: ExplorerProviderType
                get() = ExplorerProviderType.WEBDAV
        }
        val remoteMount = ExplorerMount(
            "remote_zip",
            "Remote ZIP",
            "WebDAV",
            ExplorerProviderType.WEBDAV,
            ws.outFs.rootPath,
            ""
        )
        val remoteRegistry = MountRegistry.forTesting(listOf(remoteMount to remoteFs))
        val remoteManager = ArchiveManager(
            context = null,
            mountRegistry = remoteRegistry,
            explicitStagingRoot = ws.stageDir
        )

        val stream = remoteManager.openEntryInputStream(
            mountId = "remote_zip",
            archivePath = created.primaryOutputPath,
            archiveName = "staged_read.zip",
            entryPath = "hello.txt"
        )
        val duringOpenDirs = ws.stageDir.listFiles()?.filter { it.name.startsWith("zip_open_") }.orEmpty()
        assertTrue("Expected zip_open_* staging dir while stream is open", duringOpenDirs.isNotEmpty())
        val content = stream.use { String(it.readBytes(), Charsets.UTF_8) }
        assertEquals("Staged ZIP Entry Check", content)
        val afterCloseDirs = ws.stageDir.listFiles()?.filter { it.name.startsWith("zip_open_") }.orEmpty()
        assertTrue("Expected zip_open_* staging dirs deleted on close, found $afterCloseDirs", afterCloseDirs.isEmpty())
    }
}
