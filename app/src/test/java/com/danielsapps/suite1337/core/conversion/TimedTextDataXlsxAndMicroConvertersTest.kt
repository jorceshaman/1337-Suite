package com.danielsapps.suite1337.core.conversion

import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.conversion.engines.IconFontAndLutConverters
import com.danielsapps.suite1337.core.conversion.engines.StructuredDataConverterEngine
import com.danielsapps.suite1337.core.conversion.engines.StructuredValue
import com.danielsapps.suite1337.core.conversion.engines.TimedTextAndPlaylistConverter
import com.danielsapps.suite1337.core.conversion.engines.TorrentPkiAndPimConverters
import com.danielsapps.suite1337.core.conversion.engines.WorkbookSheet
import com.danielsapps.suite1337.core.conversion.engines.XlsxAndSqliteConverterEngine
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Date

class TimedTextDataXlsxAndMicroConvertersTest {

    @Test
    fun `subtitle srt converts to vtt ass lrc whisper json and smil with fps drift offset and sdh strip`() {
        val srt = """
            1
            00:00:10,000 --> 00:00:12,000
            [music] JOHN: Hello world! (sighs)

            2
            00:01:40,000 --> 00:01:45,000
            <i>Second line</i>
        """.trimIndent()

        val opts = ConversionOptions(
            subtitleOffsetMs = 500L,
            subtitleSourceFps = SubtitleFpsPreset.FPS_23_976,
            subtitleTargetFps = SubtitleFpsPreset.FPS_25,
            stripSdhTags = true
        )
        val vtt = TimedTextAndPlaylistConverter.convertTimedText(srt, "srt", FormatConversionRegistry.SUB_VTT, opts)
        assertTrue(vtt.startsWith("WEBVTT"))
        val cues = SubtitleAndLrcFormatter.parseVtt(vtt)
        assertEquals(2, cues.size)
        // 10000 * (23.976023976 / 25) + 500 = 10090 ms
        val expectedMs = Math.round(10000.0 * ((24000.0 / 1001.0) / 25.0)) + 500L
        assertEquals(expectedMs, cues[0].startMs)
        assertEquals("Hello world!", cues[0].text)
        assertEquals("Second line", cues[1].text)

        val ass = TimedTextAndPlaylistConverter.convertTimedText(vtt, "vtt", FormatConversionRegistry.SUB_ASS, ConversionOptions())
        assertTrue(ass.contains("Dialogue:"))
        assertEquals(2, TimedTextAndPlaylistConverter.parseAss(ass).size)

        val lrc = TimedTextAndPlaylistConverter.convertTimedText(vtt, "vtt", FormatConversionRegistry.SUB_LRC, ConversionOptions())
        assertTrue(lrc.contains("[00:10."))

        val wJson = TimedTextAndPlaylistConverter.convertTimedText(vtt, "vtt", FormatConversionRegistry.SUB_WHISPER_JSON, ConversionOptions())
        assertEquals(2, TimedTextAndPlaylistConverter.parseWhisperJson(wJson).size)

        val smil = TimedTextAndPlaylistConverter.convertTimedText(vtt, "vtt", FormatConversionRegistry.SUB_SMIL, ConversionOptions())
        assertTrue(smil.contains("<smil"))
        assertEquals(2, TimedTextAndPlaylistConverter.parseSmil(smil).size)
    }

    @Test
    fun `playlist converts m3u8 pls xspf with smb path prefix remapping`() {
        val m3u8 = """
            #EXTM3U
            #EXTINF:180,Track One
            D:\Music\Album\01.flac
        """.trimIndent()
        val opts = ConversionOptions(
            playlistRemapFromPrefix = "D:\\Music\\",
            playlistRemapToPrefix = "smb://nas/Music/"
        )
        val pls = TimedTextAndPlaylistConverter.convertPlaylist(m3u8, "m3u8", FormatConversionRegistry.PL_PLS, opts)
        assertTrue(pls.contains("File1=smb://nas/Music/Album/01.flac"))
        val xspf = TimedTextAndPlaylistConverter.convertPlaylist(pls, "pls", FormatConversionRegistry.PL_XSPF, ConversionOptions())
        assertTrue(xspf.contains("<location>smb://nas/Music/Album/01.flac</location>"))
        val backM3u = TimedTextAndPlaylistConverter.convertPlaylist(xspf, "xspf", FormatConversionRegistry.PL_M3U8, ConversionOptions())
        assertTrue(backM3u.contains("smb://nas/Music/Album/01.flac"))
    }

    @Test
    fun `structured data and multi-sheet pure zip xlsx round-trip cleanly plus sql dump framing`() {
        val csv = "name,score,active\nAlice,95,true\nBob,88,false\n"
        val json = StructuredDataConverterEngine.convertText(csv, "csv", FormatConversionRegistry.DATA_JSON)
        assertTrue(json.contains("\"Alice\""))
        val tsv = StructuredDataConverterEngine.convertText(json, "json", FormatConversionRegistry.DATA_TSV)
        assertTrue(tsv.contains("Alice\t95\ttrue"))
        val jsonl = StructuredDataConverterEngine.convertText(json, "json", FormatConversionRegistry.DATA_JSONL)
        assertEquals(2, jsonl.lines().count { it.isNotBlank() })
        val yaml = StructuredDataConverterEngine.convertText(json, "json", FormatConversionRegistry.DATA_YAML)
        assertTrue(yaml.contains("name: Alice"))
        val xml = StructuredDataConverterEngine.convertText(json, "json", FormatConversionRegistry.DATA_XML)
        assertTrue(xml.contains("<name>Alice</name>"))

        val toml = StructuredDataConverterEngine.convertText(
            """{"server":{"host":"nas.local","port":8080}}""",
            "json",
            FormatConversionRegistry.DATA_TOML
        )
        assertTrue(toml.contains("[server]"))
        val fromToml = StructuredDataConverterEngine.parseToml(toml)
        val server = fromToml.entries["server"] as StructuredValue.Obj
        assertEquals(StructuredValue.Str("nas.local"), server.entries["host"])

        val sheets = listOf(
            WorkbookSheet("Users", listOf("id", "name"), listOf(listOf("1", "Alice"), listOf("2", "Bob"))),
            WorkbookSheet("Settings", listOf("key", "value"), listOf(listOf("theme", "dark")))
        )
        val xlsxBytes = ByteArrayOutputStream().use { bos ->
            XlsxAndSqliteConverterEngine.writeXlsxSheets(sheets, bos)
            bos.toByteArray()
        }
        val readBack = XlsxAndSqliteConverterEngine.readXlsxSheets(xlsxBytes)
        assertEquals(2, readBack.size)
        assertEquals("Users", readBack[0].name)
        assertEquals(listOf("2", "Bob"), readBack[0].rows[1])
        assertEquals("Settings", readBack[1].name)

        val sqlDump = XlsxAndSqliteConverterEngine.formatSqlDumpFromSheets(readBack)
        assertTrue(sqlDump.contains("BEGIN TRANSACTION;"))
        assertTrue(sqlDump.contains("CREATE TABLE \"Users\""))
        assertTrue(sqlDump.contains("INSERT INTO \"Users\" (\"id\", \"name\") VALUES ('1', 'Alice');"))
        assertTrue(sqlDump.contains("COMMIT;"))
    }

    @Test
    fun `ico icns woff v1 ttc torrent magnet checksums haldclut pki and pim round-trip`() {
        // ICO & ICNS
        val png16 = IconFontAndLutConverters.encodeRgb24Png(16, 16, ByteArray(16 * 16 * 3) { 0x22 })
        val png32 = IconFontAndLutConverters.encodeRgb24Png(32, 32, ByteArray(32 * 32 * 3) { 0x55 })
        val ico = IconFontAndLutConverters.buildIcoFromPngFrames(listOf(16 to png16, 32 to png32))
        assertArrayEquals(png32, IconFontAndLutConverters.extractLargestImageFromIco(ico))
        val icns = IconFontAndLutConverters.buildIcnsFromPngFrames(listOf(16 to png16, 32 to png32))
        assertArrayEquals(png32, IconFontAndLutConverters.extractLargestImageFromIcns(icns))

        // SFNT -> WOFF v1 -> SFNT & TTC unpacker
        val sfnt = buildMinimalSfnt(family = "SuiteTest")
        val woff = IconFontAndLutConverters.sfntToWoff(sfnt)
        assertEquals(0x774F4646, ByteBuffer.wrap(woff).order(ByteOrder.BIG_ENDIAN).getInt(0))
        val unwrapped = IconFontAndLutConverters.woffToSfnt(woff)
        assertEquals(0x00010000, ByteBuffer.wrap(unwrapped).order(ByteOrder.BIG_ENDIAN).getInt(0))
        val ttc = buildMinimalTtc(sfnt)
        val unpacked = IconFontAndLutConverters.unpackTtcCollection(ttc, "pack")
        assertEquals(1, unpacked.size)
        assertTrue(unpacked[0].first.endsWith(".ttf"))

        // .torrent -> magnet: exact SHA-1 btih + checksum sidecars
        val infoDict = "d6:lengthi1024e4:name8:test.iso12:piece lengthi16384e6:pieces0:e"
        val expectedBtih = MessageDigest.getInstance("SHA-1")
            .digest(infoDict.toByteArray(StandardCharsets.US_ASCII))
            .joinToString("") { "%02x".format(java.util.Locale.US, it) }
        val torrent = "d8:announce22:http://tracker.local/a4:info${infoDict}e".toByteArray(StandardCharsets.US_ASCII)
        val magnet = TorrentPkiAndPimConverters.torrentBytesToMagnetUri(torrent)
        assertTrue(magnet.startsWith("magnet:?xt=urn:btih:$expectedBtih"))
        assertTrue(magnet.contains("dn=test.iso"))
        val stub = TorrentPkiAndPimConverters.magnetUriToTorrentStubBytes(magnet)
        assertTrue(String(stub, StandardCharsets.US_ASCII).contains("test.iso"))

        val sfv = TorrentPkiAndPimConverters.generateChecksumSidecar("a.bin", ByteArrayInputStream("abc".toByteArray()), "sfv")
        assertEquals("a.bin 352441C2\n", sfv)
        val sha256 = TorrentPkiAndPimConverters.generateChecksumSidecar("a.bin", ByteArrayInputStream("abc".toByteArray()), "sha256")
        assertTrue(sha256.startsWith("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))

        // .cube <-> .3dl <-> HaldCLUT .png
        val cubeText = buildString {
            appendLine("TITLE \"Identity4\"")
            appendLine("LUT_3D_SIZE 4")
            for (b in 0..3) for (g in 0..3) for (r in 0..3) {
                appendLine(String.format(java.util.Locale.US, "%.6f %.6f %.6f", r / 3f, g / 3f, b / 3f))
            }
        }
        val lut = IconFontAndLutConverters.parseLut(cubeText, "cube", "Identity4")
        val lut3dl = IconFontAndLutConverters.format3dl(lut)
        val reparsed3dl = IconFontAndLutConverters.parseLut(lut3dl, "3dl", "Back")
        assertEquals(4, reparsed3dl.size)
        val haldPng = IconFontAndLutConverters.encodeHaldClutPng(lut)
        val fromHald = IconFontAndLutConverters.decodeHaldClutPngToLut(haldPng, "Hald")
        assertEquals(4, fromHald.size)

        // PKI .pem <-> .der <-> .p12 with passphrase zeroing
        BouncyCastleInitializer.ensureInstalled()
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val certHolder = JcaX509v3CertificateBuilder(
            X500Name("CN=1337SuiteTest"),
            BigInteger.valueOf(12345L),
            Date(now - 60_000L),
            Date(now + 86_400_000L),
            X500Name("CN=1337SuiteTest"),
            kp.public
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
        val cert = JcaX509CertificateConverter().getCertificate(certHolder)
        val der = cert.encoded
        val pem = TorrentPkiAndPimConverters.convertCertificate(der, "der", "pem", null)
        assertTrue(String(pem, StandardCharsets.UTF_8).contains("BEGIN CERTIFICATE"))
        val p12Pwd = "CertPass!1".toCharArray()
        val p12 = TorrentPkiAndPimConverters.convertCertificate(pem, "pem", "p12", p12Pwd)
        assertTrue(p12Pwd.all { it == '\u0000' })
        val derBack = TorrentPkiAndPimConverters.convertCertificate(p12, "p12", "der", "CertPass!1".toCharArray())
        assertArrayEquals(der, derBack)

        // PIM .vcf & .ics <-> .csv / .json
        val vcf = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Alice Doe\r\nEMAIL:alice@example.com\r\nEND:VCARD\r\n"
        val vcfJson = TorrentPkiAndPimConverters.convertVcf(vcf, asJson = true)
        assertTrue(vcfJson.contains("Alice Doe"))
        val backVcf = TorrentPkiAndPimConverters.structuredToVcf(StructuredDataConverterEngine.parse(vcfJson, "json"))
        assertTrue(backVcf.contains("BEGIN:VCARD") && backVcf.contains("FN:Alice Doe"))

        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:Launch Day\r\nDTSTART:20261225T100000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        val icsCsv = TorrentPkiAndPimConverters.convertIcs(ics, asJson = false)
        assertTrue(icsCsv.contains("Launch Day"))
        val backIcs = TorrentPkiAndPimConverters.structuredToIcs(StructuredDataConverterEngine.parse(icsCsv, "csv"))
        assertTrue(backIcs.contains("BEGIN:VEVENT") && backIcs.contains("SUMMARY:Launch Day"))
    }

    private fun buildMinimalSfnt(family: String): ByteArray {
        val strBytes = family.toByteArray(StandardCharsets.ISO_8859_1)
        val nameTbl = ByteBuffer.allocate(6 + 12 + strBytes.size).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(1); putShort(18)
            putShort(1); putShort(0); putShort(0); putShort(1)
            putShort(strBytes.size.toShort()); putShort(0)
            put(strBytes)
        }.array()
        val pad = (4 - (nameTbl.size % 4)) % 4
        val buf = ByteBuffer.allocate(12 + 16 + nameTbl.size + pad).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(0x00010000); buf.putShort(1); buf.putShort(16); buf.putShort(0); buf.putShort(0)
        buf.putInt(0x6E616D65); buf.putInt(0); buf.putInt(28); buf.putInt(nameTbl.size)
        buf.put(nameTbl)
        if (pad > 0) buf.put(ByteArray(pad))
        return buf.array()
    }

    private fun buildMinimalTtc(sfnt: ByteArray): ByteArray {
        val headerSize = 16
        val buf = ByteBuffer.allocate(headerSize + sfnt.size).order(ByteOrder.BIG_ENDIAN)
        buf.put("ttcf".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(0x00010000)
        buf.putInt(1)
        buf.putInt(headerSize)
        buf.put(sfnt)
        return buf.array()
    }
}
