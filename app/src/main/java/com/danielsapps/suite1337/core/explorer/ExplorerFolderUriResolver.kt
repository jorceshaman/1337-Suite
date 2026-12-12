package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.util.Locale

data class ResolvedFolderTarget(
    val mountId: String,
    val normalizedPath: String,
    val canonicalUri: String,
    val defaultUppercaseTitle: String
)

/**
 * Pure-JVM space- and symbol-safe folder URI resolver for `"Open in New Tab"`, bookmarks, and
 * persisted multi-tab restoration across `smb://`, `cifs://`, `sftp://`, `ftps://`, `ftp://`,
 * `webdav://`, `webdavs://`, `nextcloud://`, `cloud://`, `gdrive://`, `dropbox://`, `onedrive://`,
 * `box://`, `s3://`, `archive://`, `cryptomator://`, `content://`, `file://`, UNC `\\host\share\...`,
 * and raw `/storage/...` paths.
 *
 * Strictly avoids `java.net.URI` and `java.nio.file.Paths.get` so spaces (`1337 Suite`, `Release APK`),
 * `&`, `#`, `?`, `+`, `[`, `]`, `%`, and Unicode characters never throw syntax or path exceptions.
 */
object ExplorerFolderUriResolver {

    private val REMOTE_SCHEMES = setOf(
        "smb", "cifs", "sftp", "ftps", "ftp", "webdav", "webdavs",
        "nextcloud", "cloud", "gdrive", "dropbox", "onedrive", "box", "s3"
    )

    private val PERCENT_ESCAPE_REGEX = Regex("%[0-9A-Fa-f]{2}")

    fun resolveFromNode(
        node: ExplorerNode,
        fallbackMountTitle: String = "STORAGE"
    ): ResolvedFolderTarget {
        val normPath = ExplorerPathUtils.normalizePath(node.path.ifBlank { "/" })
        val isUriLikeName = node.name.contains("://")
        val rawTitle = if (isUriLikeName) {
            computeDefaultUppercaseTabTitle(node.name, fallbackMountTitle, isUriInput = true)
        } else {
            val cleanedName = node.name.trim().ifBlank {
                computeDefaultUppercaseTabTitle(normPath, fallbackMountTitle, isUriInput = false)
            }
            if (cleanedName.contains("%20", ignoreCase = true) && node.uriString.contains("://")) {
                SmbUriAndHostResolver.decodeSingleUriSegment(cleanedName).trim().uppercase(Locale.getDefault())
            } else {
                cleanedName.uppercase(Locale.getDefault())
            }
        }
        val canonical = node.uriString.ifBlank {
            if (node.providerType.isLocal) {
                if (normPath == "/") "file://" else "file://$normPath"
            } else {
                "${node.providerType.name.lowercase(Locale.US)}://${node.mountId}$normPath"
            }
        }
        return ResolvedFolderTarget(
            mountId = node.mountId,
            normalizedPath = normPath,
            canonicalUri = canonical,
            defaultUppercaseTitle = rawTitle.ifBlank { fallbackMountTitle.trim().uppercase(Locale.getDefault()) }
        )
    }

    fun resolveFromUriOrPath(
        rawUriOrPath: String,
        explicitMountId: String? = null,
        fallbackMountTitle: String = "STORAGE",
        mountLookup: ((scheme: String, authority: String, fullRawOrLocalPath: String) -> Pair<String, String>?)? = null
    ): ResolvedFolderTarget {
        val cleaned = SmbUriAndHostResolver.stripNullsAndPercentZero(rawUriOrPath)
        if (cleaned.isEmpty()) {
            val mid = explicitMountId?.takeIf { it.isNotBlank() } ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
            return ResolvedFolderTarget(
                mountId = mid,
                normalizedPath = "/",
                canonicalUri = if (mid == MountRegistry.PRIMARY_LOCAL_MOUNT_ID) "file://" else "$mid://",
                defaultUppercaseTitle = decodeTabTitleSegment(fallbackMountTitle, isUriInput = false)
            )
        }

        // UNC \\server\share\folder...
        if (cleaned.startsWith("\\\\")) {
            val slashConverted = "smb://" + cleaned.substring(2).replace('\\', '/')
            return resolveSchemeUri(slashConverted, explicitMountId, fallbackMountTitle, mountLookup)
        }

        val schemeIdx = findSchemeSeparator(cleaned)
        if (schemeIdx > 0) {
            return resolveSchemeUri(cleaned, explicitMountId, fallbackMountTitle, mountLookup)
        }

        // Raw path without scheme (e.g., /storage/emulated/0/1337 Suite/Release APK or /Private/1337 Suite/Release APK)
        val slashFixed = cleaned.replace('\\', '/')
        val normPath = ExplorerPathUtils.normalizePath(
            if (slashFixed.startsWith("/")) slashFixed else "/$slashFixed"
        )
        val lookupMatch = mountLookup?.invoke("file", "", normPath)
        val resolvedMountId = explicitMountId?.takeIf { it.isNotBlank() }
            ?: lookupMatch?.first
            ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
        val resolvedPath = lookupMatch?.second?.takeIf { it.isNotBlank() } ?: normPath
        val canonicalUri = if (resolvedPath == "/") "file://" else "file://$resolvedPath"
        return ResolvedFolderTarget(
            mountId = resolvedMountId,
            normalizedPath = resolvedPath,
            canonicalUri = canonicalUri,
            defaultUppercaseTitle = computeDefaultUppercaseTabTitle(resolvedPath, fallbackMountTitle, isUriInput = false)
        )
    }

    private fun resolveSchemeUri(
        rawUri: String,
        explicitMountId: String?,
        fallbackMountTitle: String,
        mountLookup: ((scheme: String, authority: String, fullRawOrLocalPath: String) -> Pair<String, String>?)?
    ): ResolvedFolderTarget {
        val schemeIdx = findSchemeSeparator(rawUri)
        val scheme = rawUri.substring(0, schemeIdx).lowercase(Locale.US)
        val rest = rawUri.substring(schemeIdx + 3)

        if (scheme == "file") {
            val localPart = when {
                rest.startsWith("localhost/", ignoreCase = true) -> rest.substring("localhost".length)
                rest.equals("localhost", ignoreCase = true) -> "/"
                else -> rest
            }
            val decodedSegs = localPart.replace('\\', '/')
                .split('/')
                .map { seg -> SmbUriAndHostResolver.decodeSingleUriSegment(seg) }
                .filter { it.isNotEmpty() && it != "." }
            val normPath = if (decodedSegs.isEmpty()) "/" else ExplorerPathUtils.normalizePath("/" + decodedSegs.joinToString("/"))
            val lookupMatch = mountLookup?.invoke("file", "", normPath)
            val resolvedMountId = explicitMountId?.takeIf { it.isNotBlank() }
                ?: lookupMatch?.first
                ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
            val canonicalUri = if (normPath == "/") "file://" else "file://$normPath"
            return ResolvedFolderTarget(
                mountId = resolvedMountId,
                normalizedPath = normPath,
                canonicalUri = canonicalUri,
                defaultUppercaseTitle = computeDefaultUppercaseTabTitle(normPath, fallbackMountTitle, isUriInput = false)
            )
        }

        // Split authority and path carefully (scanning past IPv6 brackets like [fe80::1]:445 first).
        val (authority, rawPath) = splitAuthorityAndPath(rest)
        val cleanAuthority = authority.substringAfterLast('@').trim()
        val decodedSegments = rawPath.replace('\\', '/')
            .split('/')
            .map { seg -> SmbUriAndHostResolver.decodeSingleUriSegment(seg) }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        val normPath = if (decodedSegments.isEmpty()) {
            "/"
        } else {
            ExplorerPathUtils.normalizePath("/" + decodedSegments.joinToString("/"))
        }

        val lookupMatch = mountLookup?.invoke(scheme, cleanAuthority, rawUri)
        val resolvedMountId = explicitMountId?.takeIf { it.isNotBlank() }
            ?: lookupMatch?.first
            ?: if (cleanAuthority.isNotBlank()) "remote_$cleanAuthority" else scheme
        val finalPath = lookupMatch?.second?.takeIf { it.isNotBlank() } ?: normPath

        val isRemote = scheme in REMOTE_SCHEMES
        val encodedPath = if (finalPath == "/") {
            "/"
        } else if (isRemote) {
            "/" + finalPath.trim('/').split('/').joinToString("/") { seg ->
                SmbUriAndHostResolver.encodeSingleUriSegment(seg)
            }
        } else {
            finalPath
        }
        val canonicalUri = if (cleanAuthority.isNotEmpty()) {
            "$scheme://$cleanAuthority$encodedPath"
        } else {
            "$scheme://$encodedPath"
        }
        return ResolvedFolderTarget(
            mountId = resolvedMountId,
            normalizedPath = finalPath,
            canonicalUri = canonicalUri,
            defaultUppercaseTitle = computeDefaultUppercaseTabTitle(finalPath, fallbackMountTitle, isUriInput = false)
        )
    }

    fun computeDefaultUppercaseTabTitle(
        pathOrUri: String,
        fallbackMountTitle: String = "STORAGE",
        isUriInput: Boolean = findSchemeSeparator(pathOrUri) > 0 || pathOrUri.contains("%20", ignoreCase = true)
    ): String {
        val cleaned = SmbUriAndHostResolver.stripNullsAndPercentZero(pathOrUri).replace('\\', '/')
        val rawPath = if (findSchemeSeparator(cleaned) > 0) {
            val rest = cleaned.substring(findSchemeSeparator(cleaned) + 3)
            val (_, p) = splitAuthorityAndPath(rest)
            p
        } else {
            cleaned
        }
        val trimmed = rawPath.trimEnd('/')
        val lastSegment = trimmed.substringAfterLast('/').trim()
        if (lastSegment.isEmpty()) {
            return decodeTabTitleSegment(fallbackMountTitle, isUriInput = fallbackMountTitle.contains("%20", ignoreCase = true))
        }
        return decodeTabTitleSegment(lastSegment, isUriInput = isUriInput || PERCENT_ESCAPE_REGEX.containsMatchIn(lastSegment) && cleaned.contains("://"))
    }

    fun decodeTabTitleSegment(segment: String, isUriInput: Boolean): String {
        val stripped = SmbUriAndHostResolver.stripNullsAndPercentZero(segment)
        val decoded = if (isUriInput) {
            SmbUriAndHostResolver.decodeSingleUriSegment(stripped)
        } else {
            stripped
        }
        return decoded.trim().uppercase(Locale.getDefault()).ifBlank { "STORAGE" }
    }

    fun splitAuthorityAndPath(afterScheme: String): Pair<String, String> {
        val scanStart = if (afterScheme.startsWith("[")) {
            val closeBracket = afterScheme.indexOf(']')
            if (closeBracket >= 0) closeBracket + 1 else 0
        } else {
            0
        }
        val pathStart = afterScheme.indexOf('/', startIndex = scanStart)
        return if (pathStart < 0) {
            afterScheme to "/"
        } else {
            afterScheme.substring(0, pathStart) to afterScheme.substring(pathStart)
        }
    }

    private fun findSchemeSeparator(input: String): Int {
        val idx = input.indexOf("://")
        if (idx <= 0) return -1
        for (i in 0 until idx) {
            val ch = input[i]
            val valid = ch.isLetterOrDigit() || ch == '+' || ch == '-' || ch == '.'
            if (!valid || (i == 0 && !ch.isLetter())) return -1
        }
        return idx
    }
}
