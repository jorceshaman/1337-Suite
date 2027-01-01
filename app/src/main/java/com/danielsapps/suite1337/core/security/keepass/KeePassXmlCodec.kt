package com.danielsapps.suite1337.core.security.keepass

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Arrays
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

internal object KeePassXmlCodec {

    /** Seconds between .NET epoch `0001-01-01T00:00:00Z` and Unix epoch `1970-01-01T00:00:00Z`. */
    private const val DOTNET_EPOCH_OFFSET_SECONDS = 62_135_596_800L

    fun parseXmlPayload(
        xmlBytes: ByteArray,
        formatVersion: KeePassFormatVersion,
        outerCipher: KeePassOuterCipher,
        innerStreamCipher: KeePassInnerStreamCipher,
        compressed: Boolean,
        kdfConfig: KeePassKdfConfig,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        innerBinaries: List<Pair<Boolean, ByteArray>>
    ): KeePassDatabase {
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        val rootEl = doc.documentElement
        val metaEl = directChild(rootEl, "Meta")
        val binaryMap = LinkedHashMap<String, Pair<Boolean, ByteArray>>()
        if (formatVersion.isV4) {
            innerBinaries.forEachIndexed { idx, pair -> binaryMap[idx.toString()] = pair }
        } else {
            metaEl?.let { m ->
                directChild(m, "Binaries")?.let { bins ->
                    directChildren(bins, "Binary").forEach { binEl ->
                        val id = binEl.getAttribute("ID")
                        val isComp = binEl.getAttribute("Compressed").equals("True", ignoreCase = true)
                        val raw = Base64.getDecoder().decode(binEl.textContent.orEmpty().replace(Regex("\\s+"), ""))
                        val decoded = if (isComp) gunzip(raw) else raw
                        binaryMap[id] = true to decoded
                    }
                }
            }
        }
        val meta = parseMeta(metaEl)
        val rootNodeEl = directChild(rootEl, "Root")
        val rootGroupEl = rootNodeEl?.let { directChild(it, "Group") }
        val rootGroup = if (rootGroupEl != null) {
            parseGroup(rootGroupEl, innerStream, binaryMap)
        } else {
            KeePassGroup(name = meta.databaseName)
        }
        return KeePassDatabase(
            formatVersion = formatVersion,
            outerCipher = outerCipher,
            innerStreamCipher = innerStreamCipher,
            compressed = compressed,
            kdfConfig = kdfConfig,
            meta = meta,
            rootGroup = rootGroup
        )
    }

    fun writeXmlPayload(
        db: KeePassDatabase,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream
    ): Pair<ByteArray, List<Pair<Boolean, ByteArray>>> {
        val collectedBinaries = mutableListOf<Pair<Boolean, ByteArray>>()
        val binaryIndexByKey = LinkedHashMap<String, Int>()
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?>\n")
        sb.append("<KeePassFile>\n<Meta>\n")
        sb.append("  <Generator>").append(escapeXml(db.meta.generatorName)).append("</Generator>\n")
        sb.append("  <DatabaseName>").append(escapeXml(db.meta.databaseName)).append("</DatabaseName>\n")
        sb.append("  <DatabaseDescription>").append(escapeXml(db.meta.databaseDescription)).append("</DatabaseDescription>\n")
        sb.append("  <RecycleBinEnabled>").append(if (db.meta.recycleBinEnabled) "True" else "False").append("</RecycleBinEnabled>\n")
        db.meta.recycleBinUuid?.let { binUuid ->
            sb.append("  <RecycleBinUUID>").append(encodeUuidBase64(binUuid)).append("</RecycleBinUUID>\n")
        }
        sb.append("  <HistoryMaxItems>").append(db.meta.historyMaxItems).append("</HistoryMaxItems>\n")
        sb.append("  <HistoryMaxSize>").append(db.meta.historyMaxSizeBytes).append("</HistoryMaxSize>\n")

        // Pre-collect binaries if v3.1 so <Meta><Binaries> can be emitted in place
        val entryBinaryRefs = IdentityHashMap<KeePassBinaryAttachment, Int>()
        fun collectBinaries(group: KeePassGroup) {
            fun collectFromEntry(entry: KeePassEntry) {
                entry.attachments.forEach { att ->
                    val refIdx = collectedBinaries.size
                    collectedBinaries += att.isProtected to att.data.copyOf()
                    entryBinaryRefs[att] = refIdx
                    binaryIndexByKey["${entry.uuid}:${att.name}:$refIdx"] = refIdx
                }
                entry.history.forEach { collectFromEntry(it) }
            }
            group.entries.forEach { collectFromEntry(it) }
            group.subGroups.forEach { collectBinaries(it) }
        }
        collectBinaries(db.rootGroup)

        if (!db.formatVersion.isV4) {
            sb.append("  <Binaries>\n")
            collectedBinaries.forEachIndexed { idx, (_, bytes) ->
                val gz = gzip(bytes)
                val b64 = Base64.getEncoder().encodeToString(gz)
                sb.append("    <Binary ID=\"").append(idx).append("\" Compressed=\"True\">").append(b64).append("</Binary>\n")
            }
            sb.append("  </Binaries>\n")
        }
        sb.append("</Meta>\n<Root>\n")
        writeGroup(sb, db.rootGroup, db.formatVersion, innerStream, entryBinaryRefs, indent = "  ")
        sb.append("</Root>\n</KeePassFile>\n")
        val xmlBytes = sb.toString().toByteArray(Charsets.UTF_8)
        return xmlBytes to collectedBinaries
    }

    private fun parseMeta(el: Element?): KeePassMeta {
        if (el == null) return KeePassMeta()
        val binUuidStr = childText(el, "RecycleBinUUID")
        val binUuid = binUuidStr?.takeIf { it.isNotBlank() }?.let { runCatching { decodeUuidBase64(it) }.getOrNull() }
        return KeePassMeta(
            databaseName = childText(el, "DatabaseName").orEmpty().ifBlank { "1337 Suite Vault" },
            databaseDescription = childText(el, "DatabaseDescription").orEmpty(),
            recycleBinEnabled = childText(el, "RecycleBinEnabled")?.equals("True", ignoreCase = true) ?: true,
            recycleBinUuid = binUuid?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L },
            historyMaxItems = childText(el, "HistoryMaxItems")?.toIntOrNull()?.coerceIn(1, 50) ?: 10,
            historyMaxSizeBytes = childText(el, "HistoryMaxSize")?.toLongOrNull() ?: (6L * 1024L * 1024L),
            generatorName = childText(el, "Generator").orEmpty().ifBlank { "KeePass" }
        )
    }

    private fun parseGroup(
        el: Element,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        binaryMap: Map<String, Pair<Boolean, ByteArray>>
    ): KeePassGroup {
        val uuid = childText(el, "UUID")?.let { runCatching { decodeUuidBase64(it) }.getOrNull() } ?: UUID.randomUUID()
        val timesEl = directChild(el, "Times")
        return KeePassGroup(
            uuid = uuid,
            name = childText(el, "Name").orEmpty().ifBlank { "Group" },
            notes = childText(el, "Notes").orEmpty(),
            iconId = childText(el, "IconID")?.toIntOrNull() ?: 48,
            isExpanded = childText(el, "IsExpanded")?.equals("True", ignoreCase = true) ?: true,
            createdEpochSec = parseTimeElement(timesEl, "CreationTime"),
            lastModifiedEpochSec = parseTimeElement(timesEl, "LastModificationTime"),
            entries = directChildren(el, "Entry").map { parseEntry(it, innerStream, binaryMap) },
            subGroups = directChildren(el, "Group").map { parseGroup(it, innerStream, binaryMap) }
        )
    }

    private fun parseEntry(
        el: Element,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        binaryMap: Map<String, Pair<Boolean, ByteArray>>
    ): KeePassEntry {
        val uuid = childText(el, "UUID")?.let { runCatching { decodeUuidBase64(it) }.getOrNull() } ?: UUID.randomUUID()
        val iconId = childText(el, "IconID")?.toIntOrNull() ?: 0
        val tags = childText(el, "Tags").orEmpty()
        var title = ""
        var username = ""
        var url = ""
        var notes = ""
        var password = ProtectedSecretValue.empty()
        val customFields = mutableListOf<KeePassCustomField>()

        directChildren(el, "String").forEach { strEl ->
            val key = childText(strEl, "Key").orEmpty()
            val valueEl = directChild(strEl, "Value") ?: return@forEach
            val isProtected = valueEl.getAttribute("Protected").equals("True", ignoreCase = true)
            val rawText = valueEl.textContent.orEmpty()
            val decodedProtected = if (isProtected && rawText.isNotEmpty()) {
                val cipherBytes = Base64.getDecoder().decode(rawText.replace(Regex("\\s+"), ""))
                val plainBytes = innerStream.transform(cipherBytes)
                ProtectedSecretValue.fromUtf8Bytes(plainBytes, zeroSource = true)
            } else null

            when (key) {
                "Title" -> title = decodedProtected?.let { readAndZero(it) } ?: rawText
                "UserName" -> username = decodedProtected?.let { readAndZero(it) } ?: rawText
                "URL" -> url = decodedProtected?.let { readAndZero(it) } ?: rawText
                "Notes" -> notes = decodedProtected?.let { readAndZero(it) } ?: rawText
                "Password" -> {
                    password = decodedProtected
                        ?: ProtectedSecretValue.fromUtf8Bytes(rawText.toByteArray(Charsets.UTF_8), zeroSource = true)
                }
                else -> customFields += if (isProtected) {
                    KeePassCustomField(
                        key = key,
                        isProtected = true,
                        plainValue = "",
                        protectedValue = decodedProtected ?: ProtectedSecretValue.empty()
                    )
                } else {
                    KeePassCustomField(key = key, isProtected = false, plainValue = rawText)
                }
            }
        }

        val attachments = directChildren(el, "Binary").mapNotNull { binEl ->
            val name = childText(binEl, "Key").orEmpty()
            val valEl = directChild(binEl, "Value") ?: return@mapNotNull null
            val ref = valEl.getAttribute("Ref")
            if (ref.isNotBlank()) {
                val pair = binaryMap[ref] ?: return@mapNotNull null
                KeePassBinaryAttachment(name = name, data = pair.second.copyOf(), isProtected = pair.first)
            } else {
                val text = valEl.textContent.orEmpty().replace(Regex("\\s+"), "")
                val raw = runCatching { Base64.getDecoder().decode(text) }.getOrNull() ?: return@mapNotNull null
                KeePassBinaryAttachment(name = name, data = raw, isProtected = true)
            }
        }

        val timesEl = directChild(el, "Times")
        val expires = childText(timesEl, "Expires")?.equals("True", ignoreCase = true) ?: false
        val historyEl = directChild(el, "History")
        val history = historyEl?.let { h ->
            directChildren(h, "Entry").map { parseEntry(it, innerStream, binaryMap) }
        }.orEmpty()

        return KeePassEntry(
            uuid = uuid,
            iconId = iconId,
            title = title,
            username = username,
            password = password,
            url = url,
            notes = notes,
            tags = tags,
            customFields = customFields,
            attachments = attachments,
            createdEpochSec = parseTimeElement(timesEl, "CreationTime"),
            lastModifiedEpochSec = parseTimeElement(timesEl, "LastModificationTime"),
            lastAccessedEpochSec = parseTimeElement(timesEl, "LastAccessTime"),
            expires = expires,
            expiryEpochSec = if (expires) parseTimeElement(timesEl, "ExpiryTime") else 0L,
            history = history
        )
    }

    private fun writeGroup(
        sb: StringBuilder,
        group: KeePassGroup,
        version: KeePassFormatVersion,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        binRefs: IdentityHashMap<KeePassBinaryAttachment, Int>,
        indent: String
    ) {
        sb.append(indent).append("<Group>\n")
        val inner = "$indent  "
        sb.append(inner).append("<UUID>").append(encodeUuidBase64(group.uuid)).append("</UUID>\n")
        sb.append(inner).append("<Name>").append(escapeXml(group.name)).append("</Name>\n")
        if (group.notes.isNotEmpty()) sb.append(inner).append("<Notes>").append(escapeXml(group.notes)).append("</Notes>\n")
        sb.append(inner).append("<IconID>").append(group.iconId).append("</IconID>\n")
        sb.append(inner).append("<IsExpanded>").append(if (group.isExpanded) "True" else "False").append("</IsExpanded>\n")
        writeTimes(sb, group.createdEpochSec, group.lastModifiedEpochSec, group.lastModifiedEpochSec, false, 0L, version, inner)
        group.entries.forEach { writeEntry(sb, it, version, innerStream, binRefs, inner, includeHistory = true) }
        group.subGroups.forEach { writeGroup(sb, it, version, innerStream, binRefs, inner) }
        sb.append(indent).append("</Group>\n")
    }

    private fun writeEntry(
        sb: StringBuilder,
        entry: KeePassEntry,
        version: KeePassFormatVersion,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        binRefs: IdentityHashMap<KeePassBinaryAttachment, Int>,
        indent: String,
        includeHistory: Boolean
    ) {
        sb.append(indent).append("<Entry>\n")
        val inner = "$indent  "
        sb.append(inner).append("<UUID>").append(encodeUuidBase64(entry.uuid)).append("</UUID>\n")
        sb.append(inner).append("<IconID>").append(entry.iconId).append("</IconID>\n")
        if (entry.tags.isNotEmpty()) sb.append(inner).append("<Tags>").append(escapeXml(entry.tags)).append("</Tags>\n")
        writeTimes(sb, entry.createdEpochSec, entry.lastModifiedEpochSec, entry.lastAccessedEpochSec, entry.expires, entry.expiryEpochSec, version, inner)
        writePlainString(sb, "Title", entry.title, inner)
        writePlainString(sb, "UserName", entry.username, inner)
        writeProtectedString(sb, "Password", entry.password, innerStream, inner)
        writePlainString(sb, "URL", entry.url, inner)
        writePlainString(sb, "Notes", entry.notes, inner)
        entry.customFields.forEach { cf ->
            if (cf.isProtected) {
                writeProtectedString(sb, cf.key, cf.protectedValue ?: ProtectedSecretValue.empty(), innerStream, inner)
            } else {
                writePlainString(sb, cf.key, cf.plainValue, inner)
            }
        }
        entry.attachments.forEach { att ->
            val ref = binRefs[att]
            if (ref != null) {
                sb.append(inner).append("<Binary><Key>").append(escapeXml(att.name)).append("</Key><Value Ref=\"").append(ref).append("\" /></Binary>\n")
            }
        }
        if (includeHistory && entry.history.isNotEmpty()) {
            sb.append(inner).append("<History>\n")
            entry.history.forEach { h ->
                writeEntry(sb, h, version, innerStream, binRefs, "$inner  ", includeHistory = false)
            }
            sb.append(inner).append("</History>\n")
        }
        sb.append(indent).append("</Entry>\n")
    }

    private fun writePlainString(sb: StringBuilder, key: String, value: String, indent: String) {
        sb.append(indent).append("<String><Key>").append(escapeXml(key)).append("</Key><Value>")
            .append(escapeXml(value)).append("</Value></String>\n")
    }

    private fun writeProtectedString(
        sb: StringBuilder,
        key: String,
        secret: ProtectedSecretValue,
        innerStream: KeePassCryptoPrimitives.InnerRandomStream,
        indent: String
    ) {
        val plain = secret.unmaskToUtf8Bytes()
        val maskedB64 = try {
            val encrypted = innerStream.transform(plain)
            try {
                Base64.getEncoder().encodeToString(encrypted)
            } finally {
                Arrays.fill(encrypted, 0.toByte())
            }
        } finally {
            Arrays.fill(plain, 0.toByte())
        }
        sb.append(indent).append("<String><Key>").append(escapeXml(key)).append("</Key><Value Protected=\"True\">")
            .append(maskedB64).append("</Value></String>\n")
    }

    private fun writeTimes(
        sb: StringBuilder,
        createdSec: Long,
        modifiedSec: Long,
        accessedSec: Long,
        expires: Boolean,
        expirySec: Long,
        version: KeePassFormatVersion,
        indent: String
    ) {
        fun fmt(sec: Long): String = if (version.isV4) {
            val raw = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(sec + DOTNET_EPOCH_OFFSET_SECONDS).array()
            Base64.getEncoder().encodeToString(raw)
        } else {
            DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(sec.coerceAtLeast(0L)))
        }
        sb.append(indent).append("<Times>\n")
        sb.append(indent).append("  <CreationTime>").append(fmt(createdSec)).append("</CreationTime>\n")
        sb.append(indent).append("  <LastModificationTime>").append(fmt(modifiedSec)).append("</LastModificationTime>\n")
        sb.append(indent).append("  <LastAccessTime>").append(fmt(accessedSec)).append("</LastAccessTime>\n")
        sb.append(indent).append("  <ExpiryTime>").append(fmt(if (expires) expirySec else createdSec)).append("</ExpiryTime>\n")
        sb.append(indent).append("  <Expires>").append(if (expires) "True" else "False").append("</Expires>\n")
        sb.append(indent).append("</Times>\n")
    }

    private fun parseTimeElement(timesEl: Element?, tagName: String): Long {
        val raw = childText(timesEl, tagName)?.trim().orEmpty()
        if (raw.isEmpty()) return System.currentTimeMillis() / 1000L
        runCatching { return Instant.parse(raw).epochSecond }
        return runCatching {
            val bytes = Base64.getDecoder().decode(raw)
            if (bytes.size == 8) {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long - DOTNET_EPOCH_OFFSET_SECONDS
            } else System.currentTimeMillis() / 1000L
        }.getOrDefault(System.currentTimeMillis() / 1000L)
    }

    private fun readAndZero(secret: ProtectedSecretValue): String {
        val bytes = secret.unmaskToUtf8Bytes()
        return try {
            String(bytes, Charsets.UTF_8)
        } finally {
            Arrays.fill(bytes, 0.toByte())
            secret.zeroize()
        }
    }

    internal fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    internal fun gunzip(data: ByteArray): ByteArray {
        val maxBytes = 64 * 1024 * 1024
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(data)).use { gz ->
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = gz.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw KeePassException("Decompressed KDBX payload exceeds 64 MiB limit.")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun encodeUuidBase64(uuid: UUID): String {
        val buf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
        return Base64.getEncoder().encodeToString(buf.array())
    }

    private fun decodeUuidBase64(b64: String): UUID {
        val bytes = Base64.getDecoder().decode(b64.trim())
        if (bytes.size != 16) return UUID.randomUUID()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return UUID(buf.long, buf.long)
    }

    private fun directChild(parent: Element?, name: String): Element? {
        if (parent == null) return null
        val list = parent.childNodes
        for (i in 0 until list.length) {
            val n = list.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.nodeName == name) return n as Element
        }
        return null
    }

    private fun directChildren(parent: Element?, name: String): List<Element> {
        if (parent == null) return emptyList()
        val out = mutableListOf<Element>()
        val list = parent.childNodes
        for (i in 0 until list.length) {
            val n = list.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.nodeName == name) out += n as Element
        }
        return out
    }

    private fun childText(parent: Element?, name: String): String? =
        directChild(parent, name)?.textContent

    private fun escapeXml(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private class IdentityHashMap<K : Any, V> {
        private val map = java.util.IdentityHashMap<K, V>()
        operator fun set(k: K, v: V) { map[k] = v }
        operator fun get(k: K): V? = map[k]
    }
}
