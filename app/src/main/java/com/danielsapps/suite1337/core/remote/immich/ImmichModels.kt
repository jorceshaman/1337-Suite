package com.danielsapps.suite1337.core.remote.immich

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ImmichAssetType(val apiValue: String, val label: String) {
    IMAGE("IMAGE", "Photo"),
    VIDEO("VIDEO", "Video"),
    AUDIO("AUDIO", "Audio"),
    OTHER("OTHER", "Other");

    companion object {
        fun fromApi(raw: String?): ImmichAssetType =
            entries.firstOrNull { it.apiValue.equals(raw?.trim(), ignoreCase = true) } ?: OTHER
    }
}

enum class ImmichThumbSize(val apiValue: String) {
    THUMBNAIL("thumbnail"),
    PREVIEW("preview")
}

/**
 * Strongly-typed Coil 3 request key for Immich assets.
 * Intentionally omits base URLs and credentials so Tier 1 <-> Tier 2 failover shares disk/memory
 * cache hits and API keys can never appear in URLs, cache keys, or crash logs.
 */
data class ImmichThumbnailRequest(
    val assetId: String,
    val size: ImmichThumbSize = ImmichThumbSize.THUMBNAIL
) {
    val cacheKey: String
        get() = "immich_asset:$assetId:${size.apiValue}"

    override fun toString(): String = "ImmichThumbnailRequest($assetId, ${size.apiValue})"
}

data class ImmichExifInfo(
    val make: String? = null,
    val model: String? = null,
    val lensModel: String? = null,
    val fNumber: Double? = null,
    val focalLength: Double? = null,
    val iso: Int? = null,
    val exposureTime: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val fileSizeBytes: Long? = null,
    val city: String? = null,
    val state: String? = null,
    val country: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val description: String? = null
) {
    val cameraSummary: String?
        get() = listOfNotNull(make?.takeIf { it.isNotBlank() }, model?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .takeIf { it.isNotBlank() }

    val locationSummary: String?
        get() = listOfNotNull(
            city?.takeIf { it.isNotBlank() },
            state?.takeIf { it.isNotBlank() },
            country?.takeIf { it.isNotBlank() }
        ).distinct().joinToString(", ").takeIf { it.isNotBlank() }
}

data class ImmichAsset(
    val id: String,
    val type: ImmichAssetType,
    val originalFileName: String,
    val originalMimeType: String? = null,
    val checksum: String? = null,
    val fileCreatedAtIso: String = "",
    val fileModifiedAtIso: String = "",
    val createdAtMs: Long = 0L,
    val modifiedAtMs: Long = 0L,
    val durationText: String? = null,
    val isFavorite: Boolean = false,
    val isTrashed: Boolean = false,
    val isArchived: Boolean = false,
    val livePhotoVideoId: String? = null,
    val exif: ImmichExifInfo? = null
) {
    val fileSizeBytes: Long
        get() = exif?.fileSizeBytes?.coerceAtLeast(0L) ?: 0L

    val mimeType: String
        get() = originalMimeType?.takeIf { it.isNotBlank() }
            ?: ExplorerPathUtils.guessMimeType(originalFileName, isDirectory = false)

    val isVideo: Boolean
        get() = type == ImmichAssetType.VIDEO || mimeType.startsWith("video/", ignoreCase = true)

    val isImage: Boolean
        get() = type == ImmichAssetType.IMAGE || mimeType.startsWith("image/", ignoreCase = true)

    val dateBucketKey: String
        get() = formatMonthKey(createdAtMs.takeIf { it > 0L } ?: modifiedAtMs)

    val dateBucketLabel: String
        get() = formatBucketLabel(dateBucketKey)

    companion object {
        private val MONTH_KEY_FMT = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US)
            .withZone(ZoneId.systemDefault())
        private val MONTH_LABEL_FMT = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
            .withZone(ZoneId.systemDefault())

        fun formatMonthKey(epochMs: Long): String {
            if (epochMs <= 0L) return "Unknown"
            return runCatching { MONTH_KEY_FMT.format(Instant.ofEpochMilli(epochMs)) }.getOrDefault("Unknown")
        }

        fun formatBucketLabel(rawKey: String): String {
            val clean = rawKey.trim()
            if (clean.isEmpty() || clean.equals("Unknown", ignoreCase = true)) return "Undated"
            val parsedMs = ImmichJson.parseIsoTimestampMs(clean)
            if (parsedMs > 0L) {
                return runCatching { MONTH_LABEL_FMT.format(Instant.ofEpochMilli(parsedMs)) }.getOrDefault(clean)
            }
            val ymMatch = Regex("^(\\d{4})-(\\d{2})").find(clean)
            if (ymMatch != null) {
                val iso = "${ymMatch.groupValues[1]}-${ymMatch.groupValues[2]}-01T00:00:00Z"
                val ms = ImmichJson.parseIsoTimestampMs(iso)
                if (ms > 0L) {
                    return runCatching { MONTH_LABEL_FMT.format(Instant.ofEpochMilli(ms)) }.getOrDefault(clean)
                }
            }
            return clean
        }
    }
}

data class ImmichTimeBucket(
    val timeBucket: String,
    val label: String,
    val count: Int
)

data class ImmichAlbum(
    val id: String,
    val albumName: String,
    val description: String = "",
    val assetCount: Int = 0,
    val thumbnailAssetId: String? = null,
    val isShared: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class ImmichSearchFilter(
    val query: String = "",
    val mediaType: ImmichAssetType? = null,
    val favoritesOnly: Boolean = false,
    val cameraMake: String = "",
    val cameraModel: String = "",
    val city: String = "",
    val country: String = "",
    val takenAfterIso: String = "",
    val takenBeforeIso: String = "",
    val page: Int = 1,
    val pageSize: Int = 100
) {
    val hasAnyFilter: Boolean
        get() = query.isNotBlank() ||
            mediaType != null ||
            favoritesOnly ||
            cameraMake.isNotBlank() ||
            cameraModel.isNotBlank() ||
            city.isNotBlank() ||
            country.isNotBlank() ||
            takenAfterIso.isNotBlank() ||
            takenBeforeIso.isNotBlank()
}

data class ImmichBulkCheckItem(
    val localId: String,
    val sha1Hex: String
)

data class ImmichBulkCheckResult(
    val localId: String,
    val isDuplicate: Boolean,
    val existingAssetId: String? = null,
    val reason: String? = null
)

data class ImmichUploadOutcome(
    val assetId: String,
    val status: String,
    val isDuplicate: Boolean,
    val bytesTransferred: Long,
    val tierState: TwoTierConnectionState
)

data class ImmichQuotaStats(
    val userId: String? = null,
    val userName: String? = null,
    val userQuotaBytes: Long? = null,
    val userUsedBytes: Long? = null,
    val serverDiskTotalBytes: Long? = null,
    val serverDiskUsedBytes: Long? = null,
    val serverDiskAvailableBytes: Long? = null
)

/**
 * Formats Immich authentication headers (`x-api-key` for API keys or `Authorization: Bearer` for
 * JWT / OAuth access tokens) without ever placing credentials in URLs or logs.
 */
object ImmichAuthHeaders {
    private val JWT_REGEX = Regex("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")

    fun buildHeaders(config: RemoteServiceConfig): Map<String, String> =
        buildHeaders(config.apiKeyOrToken)

    fun buildHeaders(rawApiKeyOrToken: String): Map<String, String> {
        val token = rawApiKeyOrToken.trim()
        if (token.isEmpty()) return emptyMap()
        if (token.startsWith("Bearer ", ignoreCase = true)) {
            val bare = token.substring(7).trim()
            return if (bare.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $bare")
        }
        if (JWT_REGEX.matches(token)) {
            return mapOf("Authorization" to "Bearer $token")
        }
        return mapOf("x-api-key" to token)
    }

    fun redactForLog(headers: Map<String, String>): String =
        headers.entries.joinToString(", ") { (k, _) -> "$k=<redacted>" }
}

/**
 * Single-pass streaming SHA-1 checksum calculator matching Immich's `x-immich-checksum` and
 * `/api/assets/bulk-upload-check` lowercase hex format.
 */
object ImmichSha1Hasher {
    private const val BUFFER_BYTES = 64 * 1024

    suspend fun computeSha1Hex(
        input: InputStream,
        isCancelled: () -> Boolean = { false }
    ): Pair<String, Long> = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(BUFFER_BYTES)
        var totalBytes = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (isCancelled()) throw CancellationException("SHA-1 hashing cancelled")
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
                totalBytes += read
            }
        }
        digest.digest().toLowerHex() to totalBytes
    }

    suspend fun computeSha1Hex(file: File): Pair<String, Long> = withContext(Dispatchers.IO) {
        file.inputStream().use { input ->
            computeSha1Hex(input)
        }
    }

    private fun ByteArray.toLowerHex(): String {
        val chars = "0123456789abcdef"
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = chars[v ushr 4]
            out[i * 2 + 1] = chars[v and 0x0F]
        }
        return String(out)
    }
}
