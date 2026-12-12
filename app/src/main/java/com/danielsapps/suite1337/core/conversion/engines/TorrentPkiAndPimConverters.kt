package com.danielsapps.suite1337.core.conversion.engines

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.io.StringWriter
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.CRC32

/**
 * Pure-JVM micro-converters for:
 * - `.torrent` <-> `magnet:` URI (byte-exact `4:info` slice SHA-1 `btih` + SHA-256 `btmh`)
 * - Streaming `.sfv` (CRC-32), `.md5`, and `.sha256` sidecar checksum generators
 * - `.pem` / `.crt` / `.cer` <-> `.der` <-> `.p12` / `.pfx` (`BouncyCastleInitializer`, zeroing passphrases)
 * - `.vcf` (vCard 3.0/4.0) & `.ics` (iCalendar RFC 5545) <-> `.csv` / `.json`.
 */
object TorrentPkiAndPimConverters {

    // ---- Bencode & .torrent <-> magnet: ----

    private sealed interface BVal {
        val start: Int
        val end: Int
        data class BInt(val value: Long, override val start: Int, override val end: Int) : BVal
        data class BBytes(val value: ByteArray, override val start: Int, override val end: Int) : BVal
        data class BList(val items: List<BVal>, override val start: Int, override val end: Int) : BVal
        data class BDict(val entries: LinkedHashMap<String, BVal>, override val start: Int, override val end: Int) : BVal
    }

    fun torrentBytesToMagnetUri(torrentBytes: ByteArray): String {
        val root = parseBencode(torrentBytes) as? BVal.BDict
            ?: throw IOException("Invalid .torrent file: root is not a bencoded dictionary.")
        val info = root.entries["info"] as? BVal.BDict
            ?: throw IOException("Invalid .torrent file: missing 'info' dictionary.")

        val rawInfoSlice = torrentBytes.copyOfRange(info.start, info.end)
        val infoSha1 = MessageDigest.getInstance("SHA-1").digest(rawInfoSlice).toLowerHex()
        val metaVersion = (info.entries["meta version"] as? BVal.BInt)?.value
        val name = (info.entries["name.utf-8"] as? BVal.BBytes ?: info.entries["name"] as? BVal.BBytes)
            ?.let { String(it.value, StandardCharsets.UTF_8) }
        val totalLen = (info.entries["length"] as? BVal.BInt)?.value
            ?: (info.entries["files"] as? BVal.BList)?.items?.sumOf { f ->
                ((f as? BVal.BDict)?.entries?.get("length") as? BVal.BInt)?.value ?: 0L
            }

        val trackers = LinkedHashSet<String>()
        (root.entries["announce"] as? BVal.BBytes)?.let { trackers += String(it.value, StandardCharsets.UTF_8) }
        (root.entries["announce-list"] as? BVal.BList)?.items?.forEach { tier ->
            (tier as? BVal.BList)?.items?.forEach { url ->
                (url as? BVal.BBytes)?.let { trackers += String(it.value, StandardCharsets.UTF_8) }
            }
        }
        val webSeeds = mutableListOf<String>()
        when (val urlList = root.entries["url-list"]) {
            is BVal.BBytes -> webSeeds += String(urlList.value, StandardCharsets.UTF_8)
            is BVal.BList -> urlList.items.forEach { u ->
                (u as? BVal.BBytes)?.let { webSeeds += String(it.value, StandardCharsets.UTF_8) }
            }
            else -> Unit
        }

        val params = mutableListOf("xt=urn:btih:$infoSha1")
        if (metaVersion == 2L) {
            val infoSha256 = MessageDigest.getInstance("SHA-256").digest(rawInfoSlice).toLowerHex()
            params += "xt=urn:btmh:1220$infoSha256"
        }
        if (!name.isNullOrBlank()) params += "dn=${urlEnc(name)}"
        if (totalLen != null && totalLen > 0L) params += "xl=$totalLen"
        trackers.filter { it.isNotBlank() }.forEach { tr -> params += "tr=${urlEnc(tr)}" }
        webSeeds.filter { it.isNotBlank() }.forEach { ws -> params += "ws=${urlEnc(ws)}" }
        return "magnet:?${params.joinToString("&")}"
    }

    fun magnetUriToTorrentStubBytes(magnetUri: String): ByteArray {
        val clean = magnetUri.trim()
        if (!clean.startsWith("magnet:?", ignoreCase = true)) {
            throw IOException("Input does not start with magnet:?")
        }
        val query = clean.substringAfter('?')
        var name = "magnet_item"
        var length = 0L
        val trackers = mutableListOf<String>()
        var hashHex: String? = null
        query.split('&').forEach { pair ->
            val k = pair.substringBefore('=').lowercase(Locale.US)
            val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            when (k) {
                "dn" -> if (v.isNotBlank()) name = v
                "xl" -> length = v.toLongOrNull() ?: 0L
                "tr" -> if (v.isNotBlank()) trackers += v
                "xt" -> if (v.startsWith("urn:btih:", true)) hashHex = v.substringAfter("urn:btih:")
            }
        }
        val out = ByteArrayOutputStream()
        out.write("d".toByteArray(StandardCharsets.US_ASCII))
        if (trackers.isNotEmpty()) {
            writeBencodeStr(out, "announce"); writeBencodeStr(out, trackers.first())
            writeBencodeStr(out, "announce-list")
            out.write("l".toByteArray(StandardCharsets.US_ASCII))
            trackers.forEach { tr ->
                out.write("l".toByteArray(StandardCharsets.US_ASCII))
                writeBencodeStr(out, tr)
                out.write("e".toByteArray(StandardCharsets.US_ASCII))
            }
            out.write("e".toByteArray(StandardCharsets.US_ASCII))
        }
        if (hashHex != null) {
            writeBencodeStr(out, "comment"); writeBencodeStr(out, "Magnet stub for btih:$hashHex")
        }
        writeBencodeStr(out, "info")
        out.write("d".toByteArray(StandardCharsets.US_ASCII))
        if (length > 0L) {
            writeBencodeStr(out, "length"); out.write("i${length}e".toByteArray(StandardCharsets.US_ASCII))
        }
        writeBencodeStr(out, "name"); writeBencodeStr(out, name)
        writeBencodeStr(out, "piece length"); out.write("i16384e".toByteArray(StandardCharsets.US_ASCII))
        writeBencodeStr(out, "pieces"); out.write("0:".toByteArray(StandardCharsets.US_ASCII))
        out.write("ee".toByteArray(StandardCharsets.US_ASCII))
        return out.toByteArray()
    }

    private fun writeBencodeStr(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.write("${bytes.size}:".toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
    }

    private fun parseBencode(data: ByteArray): BVal {
        var pos = 0
        fun parseNext(): BVal {
            val start = pos
            if (pos >= data.size) throw IOException("Unexpected EOF in bencode.")
            return when (val ch = data[pos].toInt().toChar()) {
                'i' -> {
                    val endIdx = data.indexOfByte('e'.code.toByte(), pos + 1)
                    if (endIdx < 0) throw IOException("Unterminated bencode integer.")
                    val v = String(data, pos + 1, endIdx - pos - 1, StandardCharsets.US_ASCII).toLong()
                    pos = endIdx + 1
                    BVal.BInt(v, start, pos)
                }
                'l' -> {
                    pos++
                    val items = mutableListOf<BVal>()
                    while (pos < data.size && data[pos] != 'e'.code.toByte()) items += parseNext()
                    pos++
                    BVal.BList(items, start, pos)
                }
                'd' -> {
                    pos++
                    val map = LinkedHashMap<String, BVal>()
                    while (pos < data.size && data[pos] != 'e'.code.toByte()) {
                        val key = parseNext() as? BVal.BBytes ?: throw IOException("Bencode dict key must be bytes.")
                        val valNode = parseNext()
                        map[String(key.value, StandardCharsets.UTF_8)] = valNode
                    }
                    pos++
                    BVal.BDict(map, start, pos)
                }
                in '0'..'9' -> {
                    val colon = data.indexOfByte(':'.code.toByte(), pos)
                    if (colon < 0) throw IOException("Missing ':' in bencode byte string.")
                    val len = String(data, pos, colon - pos, StandardCharsets.US_ASCII).toInt()
                    val payloadStart = colon + 1
                    if (payloadStart + len > data.size) throw IOException("Bencode string overflows input.")
                    val slice = data.copyOfRange(payloadStart, payloadStart + len)
                    pos = payloadStart + len
                    BVal.BBytes(slice, start, pos)
                }
                else -> throw IOException("Unexpected bencode token '$ch' at offset $pos.")
            }
        }
        return parseNext()
    }

    // ---- Streaming Checksum Sidecars ----

    fun generateChecksumSidecar(fileName: String, input: InputStream, algorithm: String): String {
        val buf = ByteArray(64 * 1024)
        return when (algorithm.lowercase(Locale.US)) {
            "sfv" -> {
                val crc = CRC32()
                while (true) {
                    val r = input.read(buf); if (r <= 0) break; crc.update(buf, 0, r)
                }
                val hex = String.format(Locale.US, "%08X", crc.value)
                "$fileName $hex\n"
            }
            "md5" -> {
                val md = MessageDigest.getInstance("MD5")
                while (true) {
                    val r = input.read(buf); if (r <= 0) break; md.update(buf, 0, r)
                }
                "${md.digest().toLowerHex()}  $fileName\n"
            }
            else -> {
                val md = MessageDigest.getInstance("SHA-256")
                while (true) {
                    val r = input.read(buf); if (r <= 0) break; md.update(buf, 0, r)
                }
                "${md.digest().toLowerHex()}  $fileName\n"
            }
        }
    }

    // ---- PKI Certificates: .pem/.crt/.cer <-> .der <-> .p12/.pfx ----

    fun convertCertificate(
        inputBytes: ByteArray,
        sourceExt: String,
        targetExt: String,
        passphrase: CharArray?
    ): ByteArray {
        BouncyCastleInitializer.ensureInstalled()
        val workingPwd = passphrase?.copyOf() ?: CharArray(0)
        try {
            val certs = mutableListOf<X509Certificate>()
            var privateKey: PrivateKey? = null
            val cf = CertificateFactory.getInstance("X.509")
            val src = sourceExt.lowercase(Locale.US)

            when (src) {
                "p12", "pfx" -> {
                    val ks = KeyStore.getInstance("PKCS12")
                    ByteArrayInputStream(inputBytes).use { ks.load(it, workingPwd) }
                    val aliases = ks.aliases()
                    while (aliases.hasMoreElements()) {
                        val alias = aliases.nextElement()
                        ks.getCertificateChain(alias)?.filterIsInstance<X509Certificate>()?.let { certs += it }
                        if (certs.isEmpty()) {
                            (ks.getCertificate(alias) as? X509Certificate)?.let { certs += it }
                        }
                        if (privateKey == null) {
                            privateKey = runCatching { ks.getKey(alias, workingPwd) as? PrivateKey }.getOrNull()
                        }
                    }
                }
                "der" -> {
                    certs += cf.generateCertificates(ByteArrayInputStream(inputBytes)).filterIsInstance<X509Certificate>()
                }
                else -> {
                    val text = String(inputBytes, StandardCharsets.UTF_8)
                    val parsedCerts = runCatching {
                        cf.generateCertificates(ByteArrayInputStream(inputBytes)).filterIsInstance<X509Certificate>()
                    }.getOrDefault(emptyList())
                    certs += parsedCerts
                    PEMParser(StringReader(text)).use { parser ->
                        val converter = JcaPEMKeyConverter()
                        while (true) {
                            val obj = parser.readObject() ?: break
                            when (obj) {
                                is PEMKeyPair -> if (privateKey == null) privateKey = converter.getKeyPair(obj).private
                                is org.bouncycastle.asn1.pkcs.PrivateKeyInfo -> if (privateKey == null) privateKey = converter.getPrivateKey(obj)
                                is PKCS8EncryptedPrivateKeyInfo -> Unit
                            }
                        }
                    }
                }
            }
            if (certs.isEmpty()) throw IOException("No X.509 certificate found in input.")

            return when (targetExt.lowercase(Locale.US)) {
                "der" -> certs.first().encoded
                "pem", "crt" -> {
                    val sw = StringWriter()
                    JcaPEMWriter(sw).use { writer ->
                        certs.forEach { writer.writeObject(it) }
                        privateKey?.let { writer.writeObject(it) }
                    }
                    sw.toString().toByteArray(StandardCharsets.UTF_8)
                }
                "p12", "pfx" -> {
                    val ks = KeyStore.getInstance("PKCS12")
                    ks.load(null, workingPwd)
                    if (privateKey != null) {
                        ks.setKeyEntry("suite1337", privateKey, workingPwd, certs.toTypedArray<Certificate>())
                    } else {
                        certs.forEachIndexed { idx, cert ->
                            ks.setCertificateEntry("cert_${idx + 1}", cert)
                        }
                    }
                    ByteArrayOutputStream().use { bos ->
                        ks.store(bos, workingPwd)
                        bos.toByteArray()
                    }
                }
                else -> throw IOException("Unsupported certificate target: $targetExt")
            }
        } finally {
            workingPwd.fill('\u0000')
            passphrase?.fill('\u0000')
        }
    }

    // ---- PIM: .vcf (vCard) & .ics (iCal) <-> .csv / .json ----

    fun convertVcf(raw: String, asJson: Boolean): String {
        val unfolded = unfoldRfcLines(raw)
        val records = mutableListOf<LinkedHashMap<String, String>>()
        var current: LinkedHashMap<String, String>? = null
        for (line in unfolded) {
            when {
                line.equals("BEGIN:VCARD", true) -> current = LinkedHashMap()
                line.equals("END:VCARD", true) -> {
                    current?.takeIf { it.isNotEmpty() }?.let { records += it }
                    current = null
                }
                current != null -> {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).substringBefore(';').uppercase(Locale.US)
                        val params = line.substring(0, colon)
                        val rawVal = line.substring(colon + 1)
                        val value = if (params.contains("QUOTED-PRINTABLE", true)) decodeQpString(rawVal) else rawVal
                        val prev = current[key]
                        current[key] = if (prev.isNullOrEmpty()) value else "$prev; $value"
                    }
                }
            }
        }
        return formatRecords(records, asJson)
    }

    fun convertIcs(raw: String, asJson: Boolean): String {
        val unfolded = unfoldRfcLines(raw)
        val records = mutableListOf<LinkedHashMap<String, String>>()
        var current: LinkedHashMap<String, String>? = null
        for (line in unfolded) {
            when {
                line.equals("BEGIN:VEVENT", true) || line.equals("BEGIN:VTODO", true) -> {
                    current = linkedMapOf("TYPE" to line.substringAfter(':').uppercase(Locale.US))
                }
                line.equals("END:VEVENT", true) || line.equals("END:VTODO", true) -> {
                    current?.let { records += it }
                    current = null
                }
                current != null -> {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).substringBefore(';').uppercase(Locale.US)
                        val value = line.substring(colon + 1).replace("\\n", "\n").replace("\\,", ",")
                        current[key] = value
                    }
                }
            }
        }
        return formatRecords(records, asJson)
    }

    fun structuredToVcf(value: StructuredValue): String {
        val (headers, rows) = StructuredDataConverterEngine.toTableRows(value)
        val upperHeaders = headers.map { it.trim().uppercase(Locale.US) }
        return buildString {
            for (row in rows) {
                val map = LinkedHashMap<String, String>()
                upperHeaders.forEachIndexed { idx, key ->
                    val cell = row.getOrElse(idx) { "" }.trim()
                    if (cell.isNotEmpty()) map[key] = cell
                }
                if (map.isEmpty()) continue
                val fullName = map["FN"] ?: map["NAME"] ?: map["FULL_NAME"] ?: map["DISPLAY_NAME"].orEmpty()
                append("BEGIN:VCARD\r\n")
                append("VERSION:4.0\r\n")
                if (fullName.isNotEmpty()) append("FN:").append(escapeVcfValue(fullName)).append("\r\n")
                map["N"]?.let { append("N:").append(it).append("\r\n") }
                (map["EMAIL"] ?: map["E-MAIL"])?.let { append("EMAIL:").append(escapeVcfValue(it)).append("\r\n") }
                (map["TEL"] ?: map["PHONE"])?.let { append("TEL:").append(escapeVcfValue(it)).append("\r\n") }
                (map["ORG"] ?: map["ORGANIZATION"] ?: map["COMPANY"])?.let { append("ORG:").append(escapeVcfValue(it)).append("\r\n") }
                map["TITLE"]?.let { append("TITLE:").append(escapeVcfValue(it)).append("\r\n") }
                (map["ADR"] ?: map["ADDRESS"])?.let { append("ADR:").append(escapeVcfValue(it)).append("\r\n") }
                map["URL"]?.let { append("URL:").append(escapeVcfValue(it)).append("\r\n") }
                map["NOTE"]?.let { append("NOTE:").append(escapeVcfValue(it)).append("\r\n") }
                append("END:VCARD\r\n")
            }
        }
    }

    fun structuredToIcs(value: StructuredValue): String {
        val (headers, rows) = StructuredDataConverterEngine.toTableRows(value)
        val upperHeaders = headers.map { it.trim().uppercase(Locale.US) }
        return buildString {
            append("BEGIN:VCALENDAR\r\n")
            append("VERSION:2.0\r\n")
            append("PRODID:-//1337 Suite//FormatConverter//EN\r\n")
            rows.forEachIndexed { rowIdx, row ->
                val map = LinkedHashMap<String, String>()
                upperHeaders.forEachIndexed { idx, key ->
                    val cell = row.getOrElse(idx) { "" }.trim()
                    if (cell.isNotEmpty()) map[key] = cell
                }
                if (map.isEmpty()) return@forEachIndexed
                val kind = if (map["TYPE"].equals("VTODO", true)) "VTODO" else "VEVENT"
                append("BEGIN:$kind\r\n")
                val uid = map["UID"] ?: "suite1337-${rowIdx + 1}@local"
                append("UID:").append(escapeIcsValue(uid)).append("\r\n")
                (map["SUMMARY"] ?: map["TITLE"])?.let { append("SUMMARY:").append(escapeIcsValue(it)).append("\r\n") }
                (map["DTSTART"] ?: map["START"])?.let { append("DTSTART:").append(it).append("\r\n") }
                (map["DTEND"] ?: map["END"])?.let { append("DTEND:").append(it).append("\r\n") }
                map["LOCATION"]?.let { append("LOCATION:").append(escapeIcsValue(it)).append("\r\n") }
                map["DESCRIPTION"]?.let { append("DESCRIPTION:").append(escapeIcsValue(it)).append("\r\n") }
                append("END:$kind\r\n")
            }
            append("END:VCALENDAR\r\n")
        }
    }

    private fun escapeVcfValue(raw: String): String =
        raw.replace("\\", "\\\\").replace("\r\n", "\\n").replace("\n", "\\n").replace(";", "\\;").replace(",", "\\,")

    private fun escapeIcsValue(raw: String): String =
        raw.replace("\\", "\\\\").replace("\r\n", "\\n").replace("\n", "\\n").replace(";", "\\;").replace(",", "\\,")

    private fun formatRecords(records: List<LinkedHashMap<String, String>>, asJson: Boolean): String {
        if (asJson) {
            val items = records.map { map ->
                val entries = LinkedHashMap<String, StructuredValue>(map.size)
                map.forEach { (k, v) -> entries[k] = StructuredValue.Str(v) }
                StructuredValue.Obj(entries)
            }
            return StructuredDataConverterEngine.serializeJson(StructuredValue.Arr(items), pretty = true) + "\n"
        }
        val headers = LinkedHashSet<String>()
        records.forEach { headers += it.keys }
        val cols = headers.toList()
        val rows = records.map { rec -> cols.map { rec[it].orEmpty() } }
        return StructuredDataConverterEngine.serializeDelimited(
            StructuredDataConverterEngine.fromTableRows(cols, rows),
            ','
        )
    }

    private fun unfoldRfcLines(raw: String): List<String> {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<String>()
        for (line in lines) {
            if ((line.startsWith(' ') || line.startsWith('\t')) && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + line.drop(1)
            } else if (line.isNotEmpty()) {
                out += line
            }
        }
        return out
    }

    private fun decodeQpString(raw: String): String {
        val bos = ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '=' && i + 2 < raw.length) {
                val b = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (b != null) { bos.write(b); i += 3; continue }
            }
            bos.write(raw[i].code and 0xFF); i++
        }
        return String(bos.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun ByteArray.indexOfByte(target: Byte, startIndex: Int): Int {
        for (i in startIndex until size) if (this[i] == target) return i
        return -1
    }

    private fun ByteArray.toLowerHex(): String = joinToString("") { String.format(Locale.US, "%02x", it) }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
