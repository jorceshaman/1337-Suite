package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

internal data class WebDavEndpointSpec(
    val scheme: String,
    val host: String,
    val port: Int,
    val basePath: String,
    val baseUriString: String
) {
    val isHttps: Boolean get() = scheme == "https"
}

internal data class WebDavHttpResponseHead(
    val statusCode: Int,
    val headers: Map<String, List<String>>,
    val bodyStream: InputStream,
    val socket: Socket
) : java.io.Closeable {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun readAllBytesAndClose(maxBytes: Int = WebDavXmlAndHelpers.MAX_XML_BODY_BYTES): ByteArray = use {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = bodyStream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("WebDAV response body exceeds $maxBytes bytes")
            }
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    override fun close() {
        runCatching { bodyStream.close() }
        runCatching { socket.close() }
    }
}

internal object WebDavXmlAndHelpers {
    const val MAX_XML_BODY_BYTES = 16 * 1024 * 1024
    const val USER_AGENT = "Suite1337-WebDAV/1.0"
    val CRLF: ByteArray = "\r\n".toByteArray(StandardCharsets.US_ASCII)

    const val PROPFIND_LIST_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:getcontenttype/>
    <d:getetag/>
  </d:prop>
</d:propfind>"""

    const val PROPFIND_QUOTA_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:quota-available-bytes/>
    <d:quota-used-bytes/>
  </d:prop>
</d:propfind>"""

    const val LOCK_EXCLUSIVE_WRITE_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:lockinfo xmlns:d="DAV:">
  <d:lockscope><d:exclusive/></d:lockscope>
  <d:locktype><d:write/></d:locktype>
  <d:owner><d:href>suite1337</d:href></d:owner>
</d:lockinfo>"""

    fun parseSha256FromWebDavChecksum(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        raw.split(Regex("\\s+")).forEach { token ->
            val idx = token.indexOf(':')
            if (idx > 0 && token.substring(0, idx).equals("SHA256", ignoreCase = true)) {
                val hex = com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
                    .normalizeSha256HexOrNull(token.substring(idx + 1))
                if (hex != null) return hex
            }
        }
        return null
    }

    fun formatLockIfHeader(lockToken: String): String {
        val clean = lockToken.trim().removeSurrounding("<", ">")
        return "(<$clean>)"
    }

    fun extractLockTokenFromXml(xmlBytes: ByteArray): String? {
        if (xmlBytes.isEmpty()) return null
        return runCatching {
            val doc = newSecureDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
            val lockTokens = directOrDescendantElementsByLocalName(doc.documentElement, "locktoken")
            lockTokens.firstNotNullOfOrNull { el ->
                firstChildTextByLocalName(el, "href")?.trim()?.removeSurrounding("<", ">")?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    fun parseExtendedMultiStatusXml(
        xmlBytes: ByteArray,
        onEntryParsed: ((Int) -> Unit)? = null
    ): List<WebDavStorageClient.DavPropEntry> {
        if (xmlBytes.isEmpty()) return emptyList()
        val doc = newSecureDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        val root = doc.documentElement
        val responses = directOrDescendantElementsByLocalName(root, "response")
        val entries = ArrayList<WebDavStorageClient.DavPropEntry>(responses.size)

        for (respEl in responses) {
            val hrefRaw = firstChildTextByLocalName(respEl, "href")?.trim().orEmpty()
            val propStats = directOrDescendantElementsByLocalName(respEl, "propstat")
            var chosenProp: Element? = null
            for (ps in propStats) {
                val statusText = firstChildTextByLocalName(ps, "status").orEmpty()
                if (statusText.contains(" 200 ")) {
                    chosenProp = directOrDescendantElementsByLocalName(ps, "prop").firstOrNull()
                    break
                }
            }
            if (chosenProp == null) {
                chosenProp = propStats.firstOrNull()?.let {
                    directOrDescendantElementsByLocalName(it, "prop").firstOrNull()
                } ?: directOrDescendantElementsByLocalName(respEl, "prop").firstOrNull()
            }

            val displayName = chosenProp?.let { firstChildTextByLocalName(it, "displayname") }?.trim()
            val resourceTypeEl = chosenProp?.let {
                directOrDescendantElementsByLocalName(it, "resourcetype").firstOrNull()
            }
            val isCollection = resourceTypeEl != null &&
                directOrDescendantElementsByLocalName(resourceTypeEl, "collection").isNotEmpty()
            val contentLen = chosenProp?.let { firstChildTextByLocalName(it, "getcontentlength") }
                ?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val lastModMs = parseHttpDateMs(chosenProp?.let { firstChildTextByLocalName(it, "getlastmodified") }?.trim())
            val contentType = chosenProp?.let { firstChildTextByLocalName(it, "getcontenttype") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val etag = chosenProp?.let { firstChildTextByLocalName(it, "getetag") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val quotaUsed = chosenProp?.let { firstChildTextByLocalName(it, "quota-used-bytes") }
                ?.trim()?.toLongOrNull()
            val quotaAvail = chosenProp?.let { firstChildTextByLocalName(it, "quota-available-bytes") }
                ?.trim()?.toLongOrNull()
            val remoteFileId = chosenProp?.let { firstChildTextByLocalName(it, "fileid") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val ocSize = chosenProp?.let { firstChildTextByLocalName(it, "size") }
                ?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
            val permissions = chosenProp?.let { firstChildTextByLocalName(it, "permissions") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val favoriteRaw = chosenProp?.let { firstChildTextByLocalName(it, "favorite") }?.trim()
            val isFavorite = favoriteRaw == "1" || favoriteRaw.equals("true", ignoreCase = true)
            val tags = chosenProp?.let { prop ->
                val tagsContainer = directOrDescendantElementsByLocalName(prop, "tags").firstOrNull()
                if (tagsContainer == null) {
                    emptyList()
                } else {
                    val tagEls = directOrDescendantElementsByLocalName(tagsContainer, "tag")
                    if (tagEls.isNotEmpty()) {
                        tagEls.mapNotNull { it.textContent?.trim()?.takeIf(String::isNotEmpty) }
                    } else {
                        tagsContainer.textContent
                            ?.split(',')
                            ?.map { it.trim() }
                            ?.filter { it.isNotEmpty() }
                            .orEmpty()
                    }
                }
            }.orEmpty()
            val hasPreviewRaw = chosenProp?.let { firstChildTextByLocalName(it, "has-preview") }?.trim()
            val hasPreview = hasPreviewRaw == "1" || hasPreviewRaw.equals("true", ignoreCase = true)
            val isEncryptedRaw = chosenProp?.let { firstChildTextByLocalName(it, "is-encrypted") }?.trim()
            val isEncrypted = isEncryptedRaw == "1" || isEncryptedRaw.equals("true", ignoreCase = true)
            val trashbinFilename = chosenProp?.let { firstChildTextByLocalName(it, "trashbin-filename") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val trashbinOrigLoc = chosenProp?.let { firstChildTextByLocalName(it, "trashbin-original-location") }
                ?.trim()?.takeIf { it.isNotBlank() }
            val trashbinDelSec = chosenProp?.let { firstChildTextByLocalName(it, "trashbin-deletion-time") }
                ?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val checksumSha256 = chosenProp?.let { prop ->
                val rawChecksums = directOrDescendantElementsByLocalName(prop, "checksums")
                    .flatMap { directOrDescendantElementsByLocalName(it, "checksum") }
                    .mapNotNull { it.textContent?.trim() } +
                    directOrDescendantElementsByLocalName(prop, "checksum").mapNotNull { it.textContent?.trim() }
                rawChecksums.firstNotNullOfOrNull(::parseSha256FromWebDavChecksum)
            }

            val hrefPath = runCatching { URI(hrefRaw).rawPath ?: hrefRaw }.getOrDefault(hrefRaw)
            entries += WebDavStorageClient.DavPropEntry(
                hrefPath = hrefPath.ifBlank { "/" },
                displayName = displayName,
                isCollection = isCollection,
                contentLength = contentLen,
                lastModifiedMs = lastModMs,
                contentType = contentType,
                etag = etag,
                quotaUsedBytes = quotaUsed,
                quotaAvailableBytes = quotaAvail,
                remoteFileId = remoteFileId,
                ocSizeBytes = ocSize,
                permissions = permissions,
                isFavorite = isFavorite,
                tags = tags,
                hasPreview = hasPreview,
                isEncrypted = isEncrypted,
                trashbinFilename = trashbinFilename,
                trashbinOriginalLocation = trashbinOrigLoc,
                trashbinDeletionTimeSec = trashbinDelSec,
                checksumSha256 = checksumSha256,
            )
            onEntryParsed?.invoke(entries.size)
        }
        return entries
    }

    fun parseSpec(rawUrl: String, config: RemoteServiceConfig, isLocalTier: Boolean): WebDavEndpointSpec {
        val trimmed = rawUrl.trim()
        val uri = URI(trimmed)
        val rawScheme = uri.scheme?.lowercase().orEmpty()
        val normalizedScheme = when (rawScheme) {
            "dav", "http" -> {
                require(isLocalTier) {
                    "Plaintext WebDAV ($rawScheme://) is not allowed on Tier 2 hosted connections; use https:// or davs://."
                }
                "http"
            }
            "davs", "https" -> "https"
            else -> throw IllegalArgumentException("Unsupported WebDAV scheme '$rawScheme'")
        }
        val host = RemoteEndpointHelper.extractUriHost(trimmed)
            ?: throw IllegalArgumentException("Missing host in WebDAV URL '$rawUrl'")
        val defaultPort = if (normalizedScheme == "https") 443 else 80
        val port = if (uri.port in 1..65535) uri.port else defaultPort
        val urlPath = uri.path?.trimEnd('/').orEmpty()
        val combinedPath = RemoteEndpointHelper.combineBaseAndVirtualPath(urlPath, config.remoteRootPath)
        val hostAuthority = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val explicitPort = if ((normalizedScheme == "http" && port != 80) || (normalizedScheme == "https" && port != 443)) {
            ":$port"
        } else ""
        return WebDavEndpointSpec(
            scheme = normalizedScheme,
            host = host,
            port = port,
            basePath = combinedPath,
            baseUriString = "$normalizedScheme://$hostAuthority$explicitPort"
        )
    }

    fun resolveNextcloudUploadsBaseUrl(spec: WebDavEndpointSpec): String? {
        val cleanBase = spec.basePath.trim('/')
        val marker = "dav/files/"
        val idx = cleanBase.indexOf(marker, ignoreCase = true)
        if (idx < 0) return null
        val prefix = cleanBase.substring(0, idx)
        val remainder = cleanBase.substring(idx + marker.length)
        val user = remainder.substringBefore('/').takeIf { it.isNotBlank() } ?: return null
        val encodedUser = encodePathSegment(user)
        val encodedPrefix = prefix.split('/').filter { it.isNotBlank() }.joinToString("/") { encodePathSegment(it) }
        val uploadPath = if (encodedPrefix.isBlank()) "/dav/uploads/$encodedUser" else "/$encodedPrefix/dav/uploads/$encodedUser"
        return "${spec.baseUriString}$uploadPath"
    }

    fun buildTargetUrl(spec: WebDavEndpointSpec, virtualPath: String, trailingSlash: Boolean): String {
        val combined = RemoteEndpointHelper.combineBaseAndVirtualPath(spec.basePath, virtualPath)
        val encodedPath = if (combined == "/") {
            "/"
        } else {
            val segments = combined.trim('/').split('/').filter { it.isNotBlank() }
                .joinToString("/") { encodePathSegment(it) }
            if (trailingSlash) "/$segments/" else "/$segments"
        }
        return "${spec.baseUriString}$encodedPath"
    }

    fun applyAuthHeader(headers: MutableMap<String, String>, config: RemoteServiceConfig) {
        val token = config.apiKeyOrToken.trim()
        val user = config.username.trim()
        val pass = config.password
        if (token.isNotBlank() && user.isBlank()) {
            headers["Authorization"] = "Bearer $token"
        } else if (user.isNotBlank() || pass.isNotEmpty() || token.isNotBlank()) {
            val effectivePass = if (pass.isNotEmpty()) pass else token
            val creds = "$user:$effectivePass".toByteArray(StandardCharsets.UTF_8)
            headers["Authorization"] = "Basic ${Base64.getEncoder().encodeToString(creds)}"
        }
    }

    fun buildHostHeader(uri: URI): String {
        val host = RemoteEndpointHelper.extractUriHost(uri.toString()) ?: uri.host.orEmpty()
        val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        return if (uri.port in 1..65535) "$hostPart:${uri.port}" else hostPart
    }

    fun buildRequestTarget(uri: URI): String {
        val path = uri.rawPath?.takeIf { it.isNotBlank() } ?: "/"
        val query = uri.rawQuery?.takeIf { it.isNotBlank() }
        return if (query != null) "$path?$query" else path
    }

    fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun decodeUrlPath(rawPath: String): String =
        runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(rawPath)

    fun isIpLiteral(host: String): Boolean {
        val clean = host.removeSurrounding("[", "]")
        if (clean.contains(':')) return true
        return clean.split('.').let { parts ->
            parts.size == 4 && parts.all { p -> p.toIntOrNull() in 0..255 }
        }
    }

    private fun newSecureDocumentBuilder() =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }.newDocumentBuilder()

    /**
     * XXE-safe streaming SAX parser for `PROPFIND Depth: 1` listings so 45,000+ file WebDAV folders
     * never materialize an entire DOM tree or `List<DavPropEntry>` in RAM.
     */
    fun parseMultiStatusStream(
        input: InputStream,
        onResponse: (hrefPath: String, displayName: String?, isCollection: Boolean, contentLength: Long, lastModifiedMs: Long) -> Unit
    ) {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val textBuf = StringBuilder(128)
        var inResponse = false
        var inPropstat = false
        var inProp = false
        var inResourcetype = false
        var propstatStatusOk = true
        var captureTag: String? = null

        var hrefRaw = ""
        var curDisplayName: String? = null
        var curIsCollection = false
        var curContentLength = 0L
        var curLastModMs = 0L
        var curStatusOk = false
        var chosenDisplayName: String? = null
        var chosenIsCollection = false
        var chosenContentLength = 0L
        var chosenLastModMs = 0L
        var hasChosenOk = false

        val handler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase(Locale.US)
                when (tag) {
                    "response" -> {
                        inResponse = true
                        hrefRaw = ""
                        chosenDisplayName = null; chosenIsCollection = false; chosenContentLength = 0L; chosenLastModMs = 0L; hasChosenOk = false
                    }
                    "propstat" -> if (inResponse) {
                        inPropstat = true
                        propstatStatusOk = false
                        curDisplayName = null; curIsCollection = false; curContentLength = 0L; curLastModMs = 0L; curStatusOk = false
                    }
                    "prop" -> if (inPropstat) inProp = true
                    "resourcetype" -> if (inProp) inResourcetype = true
                    "collection" -> if (inResourcetype) curIsCollection = true
                    "href" -> if (inResponse && !inPropstat) { textBuf.setLength(0); captureTag = "href" }
                    "status" -> if (inPropstat && !inProp) { textBuf.setLength(0); captureTag = "status" }
                    "displayname", "getcontentlength", "getlastmodified", "size" -> if (inProp) {
                        textBuf.setLength(0); captureTag = tag
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (captureTag != null) textBuf.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase(Locale.US)
                if (captureTag == tag) {
                    val value = textBuf.toString().trim()
                    when (tag) {
                        "href" -> if (hrefRaw.isEmpty()) hrefRaw = value
                        "status" -> {
                            curStatusOk = value.contains(" 200 ") || value.endsWith(" 200")
                            propstatStatusOk = curStatusOk
                        }
                        "displayname" -> if (value.isNotEmpty()) curDisplayName = value
                        "getcontentlength" -> curContentLength = value.toLongOrNull()?.coerceAtLeast(0L) ?: curContentLength
                        "size" -> value.toLongOrNull()?.takeIf { it >= 0L }?.let { curContentLength = it }
                        "getlastmodified" -> curLastModMs = parseHttpDateMs(value)
                    }
                    captureTag = null
                }
                when (tag) {
                    "resourcetype" -> inResourcetype = false
                    "prop" -> inProp = false
                    "propstat" -> if (inPropstat) {
                        if (propstatStatusOk || !hasChosenOk) {
                            chosenDisplayName = curDisplayName
                            chosenIsCollection = curIsCollection
                            chosenContentLength = curContentLength
                            chosenLastModMs = curLastModMs
                            if (propstatStatusOk) hasChosenOk = true
                        }
                        inPropstat = false
                    }
                    "response" -> if (inResponse) {
                        inResponse = false
                        if (hrefRaw.isNotEmpty()) {
                            val hrefPath = runCatching { URI(hrefRaw).rawPath ?: hrefRaw }.getOrDefault(hrefRaw)
                            onResponse(hrefPath.ifBlank { "/" }, chosenDisplayName, chosenIsCollection, chosenContentLength, chosenLastModMs)
                        }
                    }
                }
            }
        }
        factory.newSAXParser().parse(input, handler)
    }

    private fun directOrDescendantElementsByLocalName(parent: Element, targetLocalName: String): List<Element> {
        val out = ArrayList<Element>()
        val stack = ArrayDeque<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element) stack.addLast(child)
        }
        val targetLower = targetLocalName.lowercase(Locale.US)
        while (stack.isNotEmpty()) {
            val cur = stack.removeFirst()
            val local = (cur.localName ?: cur.nodeName.substringAfter(':')).lowercase(Locale.US)
            if (local == targetLower) {
                out += cur
            } else {
                val nested = cur.childNodes
                for (i in 0 until nested.length) {
                    val n = nested.item(i)
                    if (n is Element) stack.addLast(n)
                }
            }
        }
        return out
    }

    private fun firstChildTextByLocalName(parent: Element, targetLocalName: String): String? =
        directOrDescendantElementsByLocalName(parent, targetLocalName).firstOrNull()?.textContent

    private fun parseHttpDateMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrElse {
            runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
        }
    }
}
