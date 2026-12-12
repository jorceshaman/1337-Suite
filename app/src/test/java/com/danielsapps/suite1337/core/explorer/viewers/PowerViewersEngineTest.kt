package com.danielsapps.suite1337.core.explorer.viewers

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PowerViewersEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `TextEncodingDetector detects BOMs, CRLF vs LF, UTF-8, and binary NUL bytes`() {
        val utf8Lf = "line1\nline2\nhello café".toByteArray(Charsets.UTF_8)
        val resLf = TextEncodingDetector.detectFromSample(utf8Lf)
        assertEquals("UTF-8", resLf.charsetName)
        assertEquals(TextLineEnding.LF, resLf.lineEnding)
        assertEquals(0, resLf.bomLengthBytes)
        assertFalse(resLf.isLikelyBinary)

        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "alpha\r\nbeta\r\n".toByteArray(Charsets.UTF_8)
        val resBom = TextEncodingDetector.detectFromSample(utf8Bom)
        assertEquals("UTF-8", resBom.charsetName)
        assertEquals(TextLineEnding.CRLF, resBom.lineEnding)
        assertEquals(3, resBom.bomLengthBytes)
        assertFalse(resBom.isLikelyBinary)

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "hello\r\nworld".toByteArray(Charsets.UTF_16LE)
        val res16Le = TextEncodingDetector.detectFromSample(utf16Le)
        assertEquals("UTF-16LE", res16Le.charsetName)
        assertEquals(2, res16Le.bomLengthBytes)
        assertFalse(res16Le.isLikelyBinary)

        val binarySample = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01, 0x02, 0x03)
        val resBin = TextEncodingDetector.detectFromSample(binarySample)
        assertTrue(resBin.isLikelyBinary)
    }

    @Test
    fun `ChunkedTextBuffer handles multi-MB files, search, replace, undo-redo, and atomic save without OOM`() =
        runBlocking {
            val root = tempFolder.newFolder("text_multi_mb")
            val fs = LocalDirectFileSystem("local_test", "Test", root)
            val fileName = "server_large.log"
            val filePath = ExplorerPathUtils.joinPath(fs.rootPath, fileName)

            val totalLines = 36_000 // ~2.2 MiB
            File(filePath).bufferedWriter(Charsets.UTF_8).use { writer ->
                for (i in 0 until totalLines) {
                    val token = when (i) {
                        12 -> "NEEDLE_TOKEN"
                        18_450 -> "NEEDLE_TOKEN row_0042_special"
                        35_998 -> "NEEDLE_TOKEN"
                        else -> "normal_payload_entry"
                    }
                    writer.write(String.format("2026-06-01T12:00:%02dZ INFO idx=%05d %s", i % 60, i, token))
                    writer.newLine()
                }
            }

            ChunkedTextBuffer.open(fs, filePath).use { buffer ->
                assertTrue("Expected >10 chunks for >2 MiB file, got ${buffer.chunkCount}", buffer.chunkCount > 10)
                assertTrue(buffer.totalVisualLineCount >= totalLines)

                val firstLine = buffer.getVisualLine(0)?.first
                assertNotNull(firstLine)
                assertTrue(firstLine!!.text.contains("idx=00000"))

                val nearEnd = buffer.getVisualLine(35_998)?.first
                assertNotNull(nearEnd)
                assertTrue(nearEnd!!.text.contains("NEEDLE_TOKEN"))

                val plainMatches = buffer.findMatches("NEEDLE_TOKEN", caseSensitive = true, useRegex = false)
                assertEquals(3, plainMatches.size)

                val regexMatches = buffer.findMatches("row_[0-9]{4}_special", caseSensitive = true, useRegex = true)
                assertEquals(1, regexMatches.size)
                assertEquals(18_450, regexMatches.first().globalVisualLine)

                assertTrue(buffer.replaceSingleMatch(plainMatches[0], "UPDATED_ONE"))
                assertTrue(buffer.isDirty)
                assertTrue(buffer.canUndo)
                assertTrue(buffer.undo())
                assertTrue(buffer.canRedo)
                assertTrue(buffer.redo())

                val replacedCount = buffer.replaceAll("NEEDLE_TOKEN", "PATCHED_TOKEN", caseSensitive = true)
                assertEquals(2, replacedCount)

                buffer.saveAtomically(fs, filePath)
                assertFalse(buffer.isDirty)
            }

            val finalContent = File(filePath).readText(Charsets.UTF_8)
            assertTrue(finalContent.contains("UPDATED_ONE"))
            assertFalse(finalContent.contains("NEEDLE_TOKEN"))
            assertEquals(2, Regex("PATCHED_TOKEN").findAll(finalContent).count())
        }

    @Test
    fun `ChunkedTextBuffer soft-segments huge single-line JSON without corrupting line structure on save`() =
        runBlocking {
            val root = tempFolder.newFolder("text_single_line")
            val fs = LocalDirectFileSystem("local_json", "Test", root)
            val filePath = ExplorerPathUtils.joinPath(fs.rootPath, "minified.json")

            val minified = buildString {
                append("{\"items\":[")
                for (i in 0 until 850) {
                    if (i > 0) append(',')
                    append("{\"id\":$i,\"tag\":\"item_${i}_value\"}")
                }
                append("]}")
            }
            assertTrue(minified.length > 24_000)
            assertFalse('\n' in minified)
            File(filePath).writeText(minified, Charsets.UTF_8)

            ChunkedTextBuffer.open(fs, filePath).use { buffer ->
                assertTrue("Huge single line must be soft-segmented across visual lines", buffer.totalVisualLineCount > 4)
                val secondVisual = buffer.getVisualLine(1)?.first
                assertNotNull(secondVisual)
                assertTrue(secondVisual!!.isContinuation)

                val count = buffer.replaceAll("item_10_value", "UPDATED_TEN", caseSensitive = true)
                assertEquals(1, count)
                buffer.saveAtomically(fs, filePath)
            }

            val saved = File(filePath).readText(Charsets.UTF_8)
            assertFalse("Atomic save must NOT inject artificial newlines between soft segments", '\n' in saved)
            assertTrue(saved.contains("UPDATED_TEN"))
        }

    @Test
    fun `HexPagedReader pages large binary files, inspects numeric values and headers, and searches across 64KB boundaries`() =
        runBlocking {
            val root = tempFolder.newFolder("hex_viewer")
            val fs = LocalDirectFileSystem("local_hex", "Test", root)
            val filePath = ExplorerPathUtils.joinPath(fs.rootPath, "blob.bin")

            val totalSize = 256 * 1024 // 256 KiB (>3× 64 KiB search window + multiple 4 KiB pages)
            val data = ByteArray(totalSize) { idx -> (idx and 0xFF).toByte() }
            // Write PNG magic at offset 0
            val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            System.arraycopy(pngMagic, 0, data, 0, pngMagic.size)

            // Write known integers at offset 32
            ByteBuffer.wrap(data, 32, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(0x0102030405060708L)
            ByteBuffer.wrap(data, 40, 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(12.5f)

            // Place target byte sequence straddling exact 64 KiB boundary (offset 65530 .. 65541)
            val needle = "SPLIT_64K_OK".toByteArray(Charsets.US_ASCII)
            val needleOffset = 65_530L
            System.arraycopy(needle, 0, data, needleOffset.toInt(), needle.size)

            File(filePath).writeBytes(data)

            HexPagedReader(fs.openRandomAccess(filePath)).use { reader ->
                assertEquals(totalSize.toLong(), reader.fileLength)
                assertEquals("PNG Image", reader.inspectMagicHeader()?.formatLabel)

                val decodedLong = reader.decodeValueAt(32L)
                assertNotNull(decodedLong)
                assertEquals(0x0102030405060708L, decodedLong!!.int64Le)
                assertEquals(0x05060708, decodedLong.int32Le)
                assertEquals(0x08, decodedLong.uint8)

                val decodedFloat = reader.decodeValueAt(40L)
                assertEquals(12.5f, decodedFloat?.float32Le)

                val foundForward = reader.searchSequence(needle, startOffset = 0L, forward = true)
                assertEquals(needleOffset, foundForward)

                val foundBackward = reader.searchSequence(needle, startOffset = totalSize - 1L, forward = false)
                assertEquals(needleOffset, foundBackward)
            }

            assertEquals(0x1A00L, HexPagedReader.parseOffsetInput("0x1A00", 1_000_000L))
            assertEquals(4096L, HexPagedReader.parseOffsetInput("4096", 1_000_000L))
            assertArrayEquals(
                byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()),
                HexPagedReader.parseHexPattern("DE AD:BE EF")
            )
            assertNull(HexPagedReader.parseHexPattern("XYZ"))

            assertEquals("SQLite 3 DB", HexPagedReader.detectMagicSignature("SQLite format 3\u0000".toByteArray())?.formatLabel)
            assertEquals("ZIP / APK / JAR", HexPagedReader.detectMagicSignature(byteArrayOf(0x50, 0x4B, 0x03, 0x04))?.formatLabel)
            assertEquals("7-Zip Archive", HexPagedReader.detectMagicSignature(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C))?.formatLabel)
            assertEquals("RAR5 Archive", HexPagedReader.detectMagicSignature(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))?.formatLabel)
        }

    @Test
    fun `SqliteReadOnlyQueryGuard allows SELECT-WITH-EXPLAIN-safePRAGMA and blocks mutations and stacked queries`() {
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("SELECT id, name FROM tracks ORDER BY id;").isSuccess)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("WITH q AS (SELECT 1 AS a) SELECT * FROM q").isSuccess)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("EXPLAIN QUERY PLAN SELECT * FROM items").isSuccess)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA table_info('tracks')").isSuccess)
        // Quoted literals containing dangerous words/semicolons must still work
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("SELECT 'DROP TABLE x; DELETE FROM y' AS label FROM tracks").isSuccess)
        // DB-7: CASE ... END, replace(...), and getter PRAGMA must be permitted, while mutating PRAGMAs & OR REPLACE fail
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("SELECT CASE WHEN duration > 0 THEN replace(name, '_', ' ') ELSE 'N/A' END FROM tracks").isSuccess)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA journal_mode").isSuccess)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA foreign_keys").isSuccess)

        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("INSERT INTO tracks VALUES (1, 'a')").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("UPDATE tracks SET name = 'x'").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("DELETE FROM tracks").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("REPLACE INTO tracks VALUES (1, 'a')").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("DROP TABLE tracks").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("ALTER TABLE tracks ADD COLUMN z TEXT").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("ATTACH DATABASE 'other.db' AS o").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA writable_schema = ON").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA writable_schema(1)").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("PRAGMA journal_mode(DELETE)").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("END TRANSACTION").isFailure)
        assertTrue(SqliteReadOnlyQueryGuard.validateReadOnlySql("SELECT 1; DROP TABLE tracks").isFailure)
    }

    @Test
    fun `DB-5 SqliteTableExporter emits full exportHex when present`() {
        val row = listOf(
            SqliteCellValue.Blob(
                byteCount = 20,
                previewHex = "000102030405060708090A0B0C0D0E0F…",
                exportHex = "000102030405060708090A0B0C0D0E0F10111213"
            )
        )
        val csvOut = ByteArrayOutputStream()
        SqliteTableExporter.writeCsv(listOf("b"), sequenceOf(row), csvOut)
        assertEquals("b\r\n0x000102030405060708090A0B0C0D0E0F10111213\r\n", csvOut.toString(Charsets.UTF_8.name()))

        val jsonOut = ByteArrayOutputStream()
        SqliteTableExporter.writeJson(listOf("b"), sequenceOf(row), jsonOut)
        assertTrue(jsonOut.toString(Charsets.UTF_8.name()).contains("0x000102030405060708090A0B0C0D0E0F10111213"))
    }

    @Test
    fun `SqliteTableExporter formats RFC-4180 CSV and JSON rows accurately`() {
        val columns = listOf("id", "title", "ratio", "raw", "notes")
        val rows = listOf(
            listOf(
                SqliteCellValue.Integer(1L),
                SqliteCellValue.Text("Hello, \"World\"\nLine2"),
                SqliteCellValue.Real(1.25),
                SqliteCellValue.Blob(3, "AABBCC"),
                SqliteCellValue.Null
            )
        )

        val csvOut = ByteArrayOutputStream()
        SqliteTableExporter.writeCsv(columns, rows.asSequence(), csvOut)
        val csv = csvOut.toString(Charsets.UTF_8.name())
        assertEquals(
            "id,title,ratio,raw,notes\r\n1,\"Hello, \"\"World\"\"\nLine2\",1.25,<BLOB 3 B: AABBCC>,\r\n",
            csv
        )

        val jsonOut = ByteArrayOutputStream()
        SqliteTableExporter.writeJson(columns, rows.asSequence(), jsonOut)
        val json = jsonOut.toString(Charsets.UTF_8.name())
        assertTrue(json.contains("\"id\": 1"))
        assertTrue(json.contains("\"title\": \"Hello, \\\"World\\\"\\nLine2\""))
        assertTrue(json.contains("\"ratio\": 1.25"))
        assertTrue(json.contains("\"raw\": \"0xAABBCC\""))
        assertTrue(json.contains("\"notes\": null"))
    }

    @Test
    fun `ApkCertificateFormatter extracts SHA-256 SHA-1 MD5 fingerprints and scans APK ZIP entries`() {
        val certDer = buildMinimalSelfSignedX509Der()
        val parsed = ApkCertificateFormatter.parseCertificates(certDer)
        assertEquals(1, parsed.size)
        val info = parsed.first()

        val expectedSha256 = MessageDigest.getInstance("SHA-256").digest(certDer)
            .joinToString(":") { String.format("%02X", it.toInt() and 0xFF) }
        val expectedSha1 = MessageDigest.getInstance("SHA-1").digest(certDer)
            .joinToString(":") { String.format("%02X", it.toInt() and 0xFF) }
        val expectedMd5 = MessageDigest.getInstance("MD5").digest(certDer)
            .joinToString(":") { String.format("%02X", it.toInt() and 0xFF) }

        assertEquals(expectedSha256, info.sha256)
        assertEquals(expectedSha1, info.sha1)
        assertEquals(expectedMd5, info.md5)

        val apkFile = tempFolder.newFile("sample_test.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            listOf(
                "AndroidManifest.xml" to byteArrayOf(1, 2, 3),
                "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0A),
                "classes2.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0A),
                "lib/arm64-v8a/libtest.so" to byteArrayOf(0x7F, 0x45, 0x4C, 0x46),
                "lib/x86_64/libtest.so" to byteArrayOf(0x7F, 0x45, 0x4C, 0x46),
                "META-INF/CERT.RSA" to certDer
            ).forEach { (name, payload) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(payload)
                zos.closeEntry()
            }
        }

        val summary = ApkCertificateFormatter.scanApkZipStructure(apkFile)
        assertEquals(listOf("arm64-v8a", "x86_64"), summary.nativeAbis)
        assertEquals(2, summary.dexCount)
        assertEquals(6, summary.entryCount)
        assertEquals(listOf("META-INF/CERT.RSA"), summary.signatureFiles)
    }

    /**
     * Generates a valid X.509 v1 DER self-signed certificate using pure ASN.1 TLV encoding and
     * standard `java.security` RSA/SHA256withRSA APIs so the test requires zero external fixtures.
     */
    private fun buildMinimalSelfSignedX509Der(): ByteArray {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val pair = kpg.generateKeyPair()

        // OID 1.2.840.113549.1.1.11 = sha256WithRSAEncryption
        val sha256RsaAlgId = derSeq(
            byteArrayOf(0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B),
            byteArrayOf(0x05, 0x00)
        )
        // CN=1337Test (OID 2.5.4.3)
        val name = derSeq(
            derSet(
                derSeq(
                    byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03),
                    derUtf8("1337Test")
                )
            )
        )
        // Validity UTCTime: 250101000000Z .. 350101000000Z
        val validity = derSeq(
            derUtcTime("250101000000Z"),
            derUtcTime("350101000000Z")
        )
        val serial = byteArrayOf(0x02, 0x01, 0x01)
        val tbsCertificate = derSeq(
            serial,
            sha256RsaAlgId,
            name,
            validity,
            name,
            pair.public.encoded
        )
        val sigBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(tbsCertificate)
            sign()
        }
        return derSeq(
            tbsCertificate,
            sha256RsaAlgId,
            derBitString(sigBytes)
        )
    }

    private fun derSeq(vararg items: ByteArray): ByteArray = derTlv(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = derTlv(0x31, concat(*items))
    private fun derUtf8(value: String): ByteArray = derTlv(0x0C, value.toByteArray(Charsets.UTF_8))
    private fun derUtcTime(value: String): ByteArray = derTlv(0x17, value.toByteArray(Charsets.US_ASCII))
    private fun derBitString(bytes: ByteArray): ByteArray = derTlv(0x03, byteArrayOf(0x00) + bytes)

    private fun derTlv(tag: Int, body: ByteArray): ByteArray {
        val lenBytes = when {
            body.size < 128 -> byteArrayOf(body.size.toByte())
            body.size <= 0xFF -> byteArrayOf(0x81.toByte(), body.size.toByte())
            else -> byteArrayOf(0x82.toByte(), (body.size ushr 8).toByte(), (body.size and 0xFF).toByte())
        }
        return byteArrayOf(tag.toByte()) + lenBytes + body
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    @Test
    fun `FfmpegFallbackDecoder pruneThumbCacheIfNeeded enforces byte budget and ignores in-flight tmp files`() {
        val dir = tempFolder.newFolder("thumb_cache")
        val old1 = File(dir, "old1.png").apply {
            writeBytes(ByteArray(400))
            setLastModified(1_000L)
        }
        val old2 = File(dir, "old2.png").apply {
            writeBytes(ByteArray(400))
            setLastModified(2_000L)
        }
        val newest = File(dir, "newest.png").apply {
            writeBytes(ByteArray(400))
            setLastModified(3_000L)
        }
        val inFlight = File(dir, "inflight.png.abc.tmp.png").apply {
            writeBytes(ByteArray(900))
            setLastModified(500L)
        }

        com.danielsapps.suite1337.core.gallery.FfmpegFallbackDecoder.pruneThumbCacheIfNeeded(
            dir = dir,
            maxBytes = 1_000L,
            targetBytes = 500L
        )

        assertFalse("Oldest committed thumb should be evicted", old1.exists())
        assertFalse("Second oldest thumb should be evicted to reach targetBytes", old2.exists())
        assertTrue("Newest thumb within target budget should stay", newest.exists())
        assertTrue("In-flight .tmp.png file must never be pruned", inFlight.exists())
    }

    @Test
    fun `ChunkedTextBuffer non-local saveAtomically failure preserves original target, cleans temp, and keeps buffer readable`() =
        runBlocking {
            val root = tempFolder.newFolder("text_remote_fail")
            val localFs = LocalDirectFileSystem("remote_webdav", "WebDAV", root)
            val originalText = "original_line_0\noriginal_line_1\n"
            val targetPath = ExplorerPathUtils.joinPath(localFs.rootPath, "remote.txt")
            File(targetPath).writeText(originalText, Charsets.UTF_8)

            var attemptedTempUpload = false
            val failingRemoteFs = object : com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem by localFs {
                override val providerType: com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
                    get() = com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.WEBDAV

                override suspend fun openOutputStream(
                    path: String,
                    mimeType: String,
                    append: Boolean
                ): java.io.OutputStream {
                    attemptedTempUpload = true
                    val underlying = localFs.openOutputStream(path, mimeType, append)
                    return object : java.io.OutputStream() {
                        private var written = 0
                        override fun write(b: Int) {
                            if (written >= 4) throw java.io.IOException("Simulated mid-upload disconnect")
                            underlying.write(b)
                            written++
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (written >= 4) throw java.io.IOException("Simulated mid-upload disconnect")
                            val chunk = minOf(len, 4 - written)
                            underlying.write(b, off, chunk)
                            written += chunk
                            if (chunk < len) {
                                throw java.io.IOException("Simulated mid-upload disconnect")
                            }
                        }

                        override fun close() = underlying.close()
                    }
                }
            }

            ChunkedTextBuffer.open(failingRemoteFs, targetPath).use { buffer ->
                val hits = buffer.findMatches("original_line_1", caseSensitive = true, useRegex = false)
                assertEquals(1, hits.size)
                assertTrue(buffer.replaceSingleMatch(hits.first(), "modified_line_1"))

                var failureCaught = false
                try {
                    buffer.saveAtomically(failingRemoteFs, targetPath)
                } catch (_: java.io.IOException) {
                    failureCaught = true
                }

                assertTrue("Expected saveAtomically to throw IOException on failed upload", failureCaught)
                assertTrue("Expected saveAtomically to write to a temp upload path", attemptedTempUpload)
                assertEquals("original_line_0", buffer.getVisualLine(0)?.first?.text)
            }

            assertEquals(originalText, File(targetPath).readText(Charsets.UTF_8))
            val leftoverTemps = root.listFiles()?.filter { it.name.startsWith(".tmp_") }.orEmpty()
            assertTrue("Expected partial remote temp upload to be cleaned up: $leftoverTemps", leftoverTemps.isEmpty())
        }
}
