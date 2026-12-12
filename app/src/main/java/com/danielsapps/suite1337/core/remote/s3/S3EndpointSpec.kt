package com.danielsapps.suite1337.core.remote.s3

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import java.io.IOException
import java.net.URI
import java.util.Locale

enum class S3ProviderPreset(
    val id: String,
    val label: String,
    val defaultRegion: String,
    val forcePathStyle: Boolean,
    val endpointHint: String
) {
    MINIO(
        id = "minio",
        label = "MinIO (2-Tier LAN)",
        defaultRegion = "us-east-1",
        forcePathStyle = true,
        endpointHint = "http://192.168.1.20:9000"
    ),
    CLOUDFLARE_R2(
        id = "r2",
        label = "Cloudflare R2",
        defaultRegion = "auto",
        forcePathStyle = true,
        endpointHint = "https://<account-id>.r2.cloudflarestorage.com"
    ),
    BACKBLAZE_B2(
        id = "b2",
        label = "Backblaze B2",
        defaultRegion = "us-west-004",
        forcePathStyle = true,
        endpointHint = "https://s3.us-west-004.backblazeb2.com"
    ),
    AWS_S3(
        id = "aws",
        label = "Amazon S3",
        defaultRegion = "us-east-1",
        forcePathStyle = false,
        endpointHint = "https://s3.us-east-1.amazonaws.com"
    ),
    CUSTOM(
        id = "custom",
        label = "Custom S3",
        defaultRegion = "us-east-1",
        forcePathStyle = true,
        endpointHint = "https://s3.example.com"
    )
}

data class S3RequestTarget(
    val fullUrl: String,
    val hostHeader: String,
    val canonicalUriPath: String,
    val queryParams: List<Pair<String, String>>
)

data class S3EndpointSpec(
    val scheme: String,
    val baseHost: String,
    val port: Int,
    val basePathPrefix: String,
    val bucket: String,
    val keyPrefix: String,
    val region: String,
    val accessKeyId: String,
    val secretAccessKey: String,
    val sessionToken: String,
    val usePathStyle: Boolean
) {
    val effectiveHostHeader: String
        get() {
            val targetHost = if (usePathStyle) baseHost else "$bucket.$baseHost"
            val bracketed = if (':' in targetHost && !targetHost.startsWith("[")) "[$targetHost]" else targetHost
            val isDefaultPort = port == -1 || (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            return if (isDefaultPort) bracketed else "$bracketed:$port"
        }

    fun toObjectKey(virtualPath: String, isDirectory: Boolean = false): String {
        val norm = ExplorerPathUtils.normalizePath(virtualPath).trim('/')
        val combined = listOf(keyPrefix, norm)
            .filter { it.isNotBlank() }
            .joinToString("/")
        return when {
            combined.isEmpty() -> ""
            isDirectory -> "${combined.trimEnd('/')}/"
            else -> combined.trimEnd('/')
        }
    }

    fun fromObjectKeyToVirtualPath(objectKey: String): String {
        val cleanKey = objectKey.trim('/')
        val stripped = if (keyPrefix.isNotEmpty() && cleanKey == keyPrefix) {
            ""
        } else if (keyPrefix.isNotEmpty() && cleanKey.startsWith("$keyPrefix/")) {
            cleanKey.removePrefix("$keyPrefix/")
        } else {
            cleanKey
        }
        return if (stripped.isEmpty()) "/" else "/$stripped"
    }

    fun buildTarget(
        objectKey: String = "",
        queryParams: List<Pair<String, String>> = emptyList()
    ): S3RequestTarget {
        val pathSegments = ArrayList<String>()
        if (basePathPrefix.isNotBlank()) {
            basePathPrefix.split('/').filter { it.isNotEmpty() }.forEach(pathSegments::add)
        }
        if (usePathStyle) {
            pathSegments += bucket
        }
        val cleanKey = objectKey.trimStart('/')
        val trailingSlash = objectKey.endsWith("/") && cleanKey.isNotEmpty()
        if (cleanKey.isNotEmpty()) {
            cleanKey.trimEnd('/').split('/').filter { it.isNotEmpty() }.forEach(pathSegments::add)
        }

        val rawUnencodedPath = if (pathSegments.isEmpty()) {
            "/"
        } else {
            "/" + pathSegments.joinToString("/") + if (trailingSlash) "/" else ""
        }
        val encodedPath = AwsSigV4Signer.encodeCanonicalPath(rawUnencodedPath)
        val encodedQuery = AwsSigV4Signer.encodeCanonicalQuery(queryParams)

        val hostHeader = effectiveHostHeader
        val fullUrl = buildString {
            append(scheme).append("://").append(hostHeader).append(encodedPath)
            if (encodedQuery.isNotEmpty()) {
                append('?').append(encodedQuery)
            }
        }
        return S3RequestTarget(
            fullUrl = fullUrl,
            hostHeader = hostHeader,
            canonicalUriPath = rawUnencodedPath,
            queryParams = queryParams
        )
    }

    companion object {
        fun fromConfig(baseUrl: String, config: RemoteServiceConfig): S3EndpointSpec {
            val trimmed = baseUrl.trim().trimEnd('/')
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: throw IOException("Malformed S3 endpoint URL.")
            val scheme = uri.scheme?.lowercase(Locale.US)?.takeIf { it == "http" || it == "https" }
                ?: throw IOException("S3 endpoint must start with http:// or https://")
            val host = uri.host?.takeIf { it.isNotBlank() }
                ?: throw IOException("Missing S3 endpoint host.")
            val bucket = config.effectiveS3Bucket
            if (bucket.isBlank()) throw IOException("S3 bucket name is required.")
            val accessKey = config.effectiveS3AccessKey
            if (accessKey.isBlank() || config.password.isBlank()) {
                throw IOException("S3 Access Key ID and Secret Access Key are required.")
            }

            val isIpOrLocal = host.equals("localhost", ignoreCase = true) ||
                host.all { it.isDigit() || it == '.' } ||
                ':' in host
            val usePathStyle = config.s3ForcePathStyle || isIpOrLocal || '.' in bucket

            return S3EndpointSpec(
                scheme = scheme,
                baseHost = host,
                port = uri.port,
                basePathPrefix = uri.rawPath?.trim('/').orEmpty(),
                bucket = bucket,
                keyPrefix = config.effectiveS3Prefix,
                region = config.s3Region.trim().ifBlank { "us-east-1" },
                accessKeyId = accessKey,
                secretAccessKey = config.password,
                sessionToken = config.s3SessionToken.trim(),
                usePathStyle = usePathStyle
            )
        }
    }
}
