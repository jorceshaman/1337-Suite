package com.danielsapps.suite1337.core.remote.s3

import com.danielsapps.suite1337.core.security.Hashing
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class SigV4SignedHeaders(
    val headers: Map<String, String>,
    val canonicalRequest: String,
    val stringToSign: String,
    val signatureHex: String,
    val authorizationHeader: String
)

/**
 * Pure-Kotlin AWS Signature Version 4 (`AWS4-HMAC-SHA256`) request signer supporting
 * Amazon S3, MinIO, Cloudflare R2, and Backblaze B2 S3-compatible endpoints.
 */
object AwsSigV4Signer {

    const val EMPTY_PAYLOAD_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private const val SERVICE_S3 = "s3"

    private val AMZ_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        .withZone(ZoneOffset.UTC)
    private val DATE_STAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
        .withZone(ZoneOffset.UTC)

    fun signRequest(
        method: String,
        hostHeader: String,
        canonicalUriPath: String,
        queryParams: List<Pair<String, String>> = emptyList(),
        additionalHeaders: Map<String, String> = emptyMap(),
        payloadSha256Hex: String = EMPTY_PAYLOAD_SHA256,
        accessKeyId: String,
        secretAccessKey: String,
        region: String,
        sessionToken: String? = null,
        service: String = SERVICE_S3,
        now: Instant = Instant.now()
    ): SigV4SignedHeaders {
        val cleanRegion = region.trim().ifBlank { "us-east-1" }
        val cleanAccess = accessKeyId.trim()
        val cleanSecret = secretAccessKey
        val amzDate = AMZ_DATE_FORMAT.format(now)
        val dateStamp = DATE_STAMP_FORMAT.format(now)

        val canonicalUri = encodeCanonicalPath(canonicalUriPath)
        val canonicalQuery = encodeCanonicalQuery(queryParams)

        val sortedHeaders = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        additionalHeaders.forEach { (k, v) ->
            val lower = k.trim().lowercase(Locale.US)
            if (lower.isNotEmpty() && lower != "authorization") {
                sortedHeaders[lower] = normalizeHeaderValue(v)
            }
        }
        sortedHeaders["host"] = normalizeHeaderValue(hostHeader)
        sortedHeaders["x-amz-content-sha256"] = payloadSha256Hex
        sortedHeaders["x-amz-date"] = amzDate
        if (!sessionToken.isNullOrBlank()) {
            sortedHeaders["x-amz-security-token"] = normalizeHeaderValue(sessionToken)
        }

        val canonicalHeadersBuilder = StringBuilder()
        val signedHeadersList = ArrayList<String>(sortedHeaders.size)
        sortedHeaders.entries.sortedBy { it.key.lowercase(Locale.US) }.forEach { (k, v) ->
            val lower = k.lowercase(Locale.US)
            signedHeadersList += lower
            canonicalHeadersBuilder.append(lower).append(':').append(v).append('\n')
        }
        val signedHeaders = signedHeadersList.joinToString(";")

        val canonicalRequest = buildString {
            append(method.uppercase(Locale.US)).append('\n')
            append(canonicalUri).append('\n')
            append(canonicalQuery).append('\n')
            append(canonicalHeadersBuilder).append('\n')
            append(signedHeaders).append('\n')
            append(payloadSha256Hex)
        }

        val credentialScope = "$dateStamp/$cleanRegion/$service/aws4_request"
        val canonicalHash = sha256Hex(canonicalRequest.toByteArray(StandardCharsets.UTF_8))
        val stringToSign = buildString {
            append(ALGORITHM).append('\n')
            append(amzDate).append('\n')
            append(credentialScope).append('\n')
            append(canonicalHash)
        }

        val signingKey = deriveSigningKey(cleanSecret, dateStamp, cleanRegion, service)
        val signatureHex = toHexLower(hmacSha256(signingKey, stringToSign.toByteArray(StandardCharsets.UTF_8)))
        val authHeader = "$ALGORITHM Credential=$cleanAccess/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signatureHex"

        val finalHeaders = LinkedHashMap<String, String>(sortedHeaders.size + 1)
        sortedHeaders.forEach { (k, v) -> finalHeaders[k] = v }
        finalHeaders["Authorization"] = authHeader

        return SigV4SignedHeaders(
            headers = finalHeaders,
            canonicalRequest = canonicalRequest,
            stringToSign = stringToSign,
            signatureHex = signatureHex,
            authorizationHeader = authHeader
        )
    }

    fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    fun encodeCanonicalPath(rawPath: String): String {
        if (rawPath.isEmpty() || rawPath == "/") return "/"
        val hasLeadingSlash = rawPath.startsWith("/")
        val hasTrailingSlash = rawPath.length > 1 && rawPath.endsWith("/")
        val segments = rawPath.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return "/"
        val encoded = segments.joinToString("/") { uriEncode(it, encodeSlash = true) }
        return buildString {
            if (hasLeadingSlash) append('/')
            append(encoded)
            if (hasTrailingSlash) append('/')
        }
    }

    fun encodeCanonicalQuery(params: List<Pair<String, String>>): String {
        if (params.isEmpty()) return ""
        return params.map { (k, v) -> uriEncode(k, encodeSlash = true) to uriEncode(v, encodeSlash = true) }
            .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            .joinToString("&") { (ek, ev) -> "$ek=$ev" }
    }

    fun uriEncode(input: String, encodeSlash: Boolean): String {
        val bytes = input.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            when {
                isUnreserved -> sb.append(c.toChar())
                c == '/'.code && !encodeSlash -> sb.append('/')
                else -> {
                    sb.append('%')
                    sb.append(HEX_UPPER[(c ushr 4) and 0x0F])
                    sb.append(HEX_UPPER[c and 0x0F])
                }
            }
        }
        return sb.toString()
    }

    private fun deriveSigningKey(
        secretKey: String,
        dateStamp: String,
        region: String,
        service: String
    ): ByteArray {
        val kSecret = ("AWS4$secretKey").toByteArray(StandardCharsets.UTF_8)
        val kDate = hmacSha256(kSecret, dateStamp.toByteArray(StandardCharsets.UTF_8))
        val kRegion = hmacSha256(kDate, region.toByteArray(StandardCharsets.UTF_8))
        val kService = hmacSha256(kRegion, service.toByteArray(StandardCharsets.UTF_8))
        return hmacSha256(kService, "aws4_request".toByteArray(StandardCharsets.UTF_8))
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun normalizeHeaderValue(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")

    private fun toHexLower(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_LOWER[(v ushr 4) and 0x0F])
            sb.append(HEX_LOWER[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
    private val HEX_LOWER = "0123456789abcdef".toCharArray()
}
