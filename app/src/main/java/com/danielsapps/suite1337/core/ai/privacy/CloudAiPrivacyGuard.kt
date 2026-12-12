package com.danielsapps.suite1337.core.ai.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.remote.RemoteAiTierLimits
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

sealed interface CloudPrivacyDecision {
    data object Allowed : CloudPrivacyDecision

    data class Blocked(
        val reason: String,
        val isProtectedPath: Boolean,
        val requiresUnlock: Boolean = false,
        val isGlobalPolicyBlocked: Boolean = false,
        val uiReason: UiText? = null
    ) : CloudPrivacyDecision
}

/**
 * Snapshot of global opt-in / kill-switch policy for external Cloud BYOK providers.
 * Defaults keep all Cloud BYOK providers disabled (`allowByokCloudAi = false`).
 */
data class CloudByokPolicySnapshot(
    val allowByokCloudAi: Boolean = false,
    val hardBlockCloudAi: Boolean = false
) {
    val isExternalCloudPermitted: Boolean
        get() = allowByokCloudAi && !hardBlockCloudAi
}

enum class AiProviderPrivacyTier(
    val displayLabel: String,
    val shortBadge: String,
    @param:StringRes @get:StringRes val displayLabelRes: Int,
    @param:StringRes @get:StringRes val shortBadgeRes: Int
) {
    ON_DEVICE(
        displayLabel = "On-Device (Offline)",
        shortBadge = "ON-DEVICE",
        displayLabelRes = R.string.ai_privacy_tier_on_device,
        shortBadgeRes = R.string.ai_privacy_tier_on_device_short
    ),
    TIER_1_SELF_HOSTED(
        displayLabel = "Tier 1 LAN Self-Hosted",
        shortBadge = "TIER 1 LAN",
        displayLabelRes = R.string.ai_privacy_tier_local_lan,
        shortBadgeRes = R.string.ai_privacy_tier_local_lan_short
    ),
    TIER_2_SELF_HOSTED(
        displayLabel = "Tier 2 Hosted Self-Hosted",
        shortBadge = "TIER 2 HOSTED",
        displayLabelRes = R.string.ai_privacy_tier_remote_self_hosted,
        shortBadgeRes = R.string.ai_privacy_tier_remote_self_hosted_short
    ),
    EXTERNAL_CLOUD_BYOK(
        displayLabel = "External Cloud BYOK",
        shortBadge = "CLOUD BYOK",
        displayLabelRes = R.string.ai_privacy_tier_cloud_byok,
        shortBadgeRes = R.string.ai_privacy_tier_cloud_byok_short
    )
}

data class AiProviderBadgeInfo(
    val tier: AiProviderPrivacyTier,
    val title: String,
    val subtitle: String,
    val serviceId: RemoteServiceId? = null,
    val isExternalCloud: Boolean = tier == AiProviderPrivacyTier.EXTERNAL_CLOUD_BYOK,
    val titleUiText: UiText? = null,
    val subtitleUiText: UiText? = null
)

data class SanitizedOutboundImage(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val exifMetadataStripped: Boolean,
    val removedMetadataSegments: Int,
    val wasDownscaled: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SanitizedOutboundImage) return false
        return bytes.contentEquals(other.bytes) &&
            mimeType == other.mimeType &&
            width == other.width &&
            height == other.height &&
            exifMetadataStripped == other.exifMetadataStripped &&
            removedMetadataSegments == other.removedMetadataSegments &&
            wasDownscaled == other.wasDownscaled
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + exifMetadataStripped.hashCode()
        result = 31 * result + removedMetadataSegments
        result = 31 * result + wasDownscaled.hashCode()
        return result
    }
}

data class ExifSanitizeResult(
    val bytes: ByteArray,
    val removedSegments: Int,
    val containerFormat: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExifSanitizeResult) return false
        return bytes.contentEquals(other.bytes) &&
            removedSegments == other.removedSegments &&
            containerFormat == other.containerFormat
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + removedSegments
        result = 31 * result + containerFormat.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin in-memory metadata sanitizer for JPEG, PNG, and WebP containers.
 *
 * Strips EXIF (GPS coordinates, camera/lens serial numbers, timestamps, MakerNotes), XMP, IPTC,
 * ICC/COM text comments, and PNG text/time/eXIf chunks before bytes leave the device, with zero
 * Android framework dependencies so JVM unit tests verify byte-level stripping deterministically.
 */
object ExifByteSanitizer {

    /** Zero-length IEND chunk (length, type, CRC) used to terminate a PNG after an unparseable tail is dropped. */
    private val PNG_IEND_CHUNK = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())

    fun stripMetadataInMemory(rawBytes: ByteArray, mimeType: String? = null): ExifSanitizeResult {
        if (rawBytes.size < 8) {
            return ExifSanitizeResult(rawBytes, removedSegments = 0, containerFormat = "UNKNOWN")
        }
        val cleanMime = mimeType?.lowercase(Locale.US).orEmpty()
        return when {
            isJpeg(rawBytes) || cleanMime.contains("jpeg") || cleanMime.contains("jpg") ->
                if (isJpeg(rawBytes)) stripJpegSegments(rawBytes)
                else ExifSanitizeResult(rawBytes, 0, "JPEG")
            isPng(rawBytes) || cleanMime.contains("png") ->
                if (isPng(rawBytes)) stripPngChunks(rawBytes)
                else ExifSanitizeResult(rawBytes, 0, "PNG")
            isWebp(rawBytes) || cleanMime.contains("webp") ->
                if (isWebp(rawBytes)) stripWebpChunks(rawBytes)
                else ExifSanitizeResult(rawBytes, 0, "WEBP")
            else -> ExifSanitizeResult(rawBytes, removedSegments = 0, containerFormat = "UNKNOWN")
        }
    }

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8

    fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val sig = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A
        )
        for (i in sig.indices) {
            if (bytes[i] != sig[i]) return false
        }
        return true
    }

    fun isWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
    }

    private fun stripJpegSegments(bytes: ByteArray): ExifSanitizeResult {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(0xFF)
        out.write(0xD8)
        var pos = 2
        var removed = 0

        while (pos < bytes.size) {
            // Skip any fill 0xFF bytes
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) != 0xFF) {
                pos++
            }
            if (pos >= bytes.size) break
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) {
                pos++
            }
            if (pos >= bytes.size) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0xD9) { // EOI
                out.write(0xFF)
                out.write(0xD9)
                break
            }
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(0xFF)
                out.write(marker)
                continue
            }
            if (marker == 0xDA) { // SOS: stream image scans up to EOI (0xFF 0xD9), stripping trailing post-EOI metadata
                if (pos + 2 > bytes.size) {
                    out.write(0xFF)
                    out.write(0xDA)
                    out.write(bytes, pos, bytes.size - pos)
                    break
                }
                val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                if (segLen < 2 || pos + segLen > bytes.size) {
                    // Fail closed: an unparseable scan header means we cannot prove the tail holds no metadata.
                    out.write(0xFF)
                    out.write(0xD9)
                    removed++
                    break
                }
                out.write(0xFF)
                out.write(0xDA)
                out.write(bytes, pos, segLen)
                pos += segLen

                var hitEoi = false
                while (pos < bytes.size) {
                    val b = bytes[pos].toInt() and 0xFF
                    pos++
                    if (b != 0xFF) {
                        out.write(b)
                        continue
                    }
                    // Consume any 0xFF fill bytes per ITU-T T.81
                    var fillCount = 1
                    while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) {
                        pos++
                        fillCount++
                    }
                    if (pos >= bytes.size) {
                        repeat(fillCount) { out.write(0xFF) }
                        break
                    }
                    val nextMarker = bytes[pos].toInt() and 0xFF
                    when {
                        nextMarker == 0x00 || nextMarker in 0xD0..0xD7 -> {
                            repeat(fillCount) { out.write(0xFF) }
                            out.write(nextMarker)
                            pos++
                        }
                        nextMarker == 0xD9 -> {
                            out.write(0xFF)
                            out.write(0xD9)
                            pos++
                            if (pos < bytes.size) removed++
                            hitEoi = true
                            break
                        }
                        else -> {
                            // Another structural marker (e.g. progressive JPEG next scan/DHT): hand back to outer loop
                            pos--
                            break
                        }
                    }
                }
                if (hitEoi) break
                continue
            }
            if (pos + 2 > bytes.size) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > bytes.size) {
                // Corrupt segment length. Copying the remainder verbatim (the old behaviour) let a crafted file hide an
                // EXIF/GPS APP1 behind one bad length and have it leave the device untouched, so fail closed: drop the
                // unparseable tail and end the image cleanly.
                out.write(0xFF)
                out.write(0xD9)
                removed++
                break
            }
            // Strip APP1..APP15 (0xE1..0xEF: EXIF/GPS/XMP/IPTC/ICC/MakerNotes) and COM (0xFE)
            val shouldStrip = (marker in 0xE1..0xEF) || marker == 0xFE
            if (shouldStrip) {
                removed++
            } else {
                out.write(0xFF)
                out.write(marker)
                out.write(bytes, pos, segLen)
            }
            pos += segLen
        }
        return ExifSanitizeResult(
            bytes = out.toByteArray(),
            removedSegments = removed,
            containerFormat = "JPEG"
        )
    }

    private fun stripPngChunks(bytes: ByteArray): ExifSanitizeResult {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 8)
        var pos = 8
        var removed = 0
        val metadataChunkTypes = setOf("eXIf", "tEXt", "zTXt", "iTXt", "tIME")
        var sawIend = false

        while (pos + 12 <= bytes.size) {
            val chunkLen = readIntBe(bytes, pos)
            if (chunkLen < 0 || pos + 12L + chunkLen.toLong() > bytes.size.toLong()) {
                // Fail closed (see JPEG): never forward bytes we could not parse; terminate with a valid IEND.
                out.write(PNG_IEND_CHUNK)
                removed++
                break
            }
            val type = String(bytes, pos + 4, 4, StandardCharsets.US_ASCII)
            val totalChunkBytes = 12 + chunkLen
            if (type in metadataChunkTypes) {
                removed++
            } else {
                out.write(bytes, pos, totalChunkBytes)
            }
            pos += totalChunkBytes
            if (type == "IEND") {
                sawIend = true
                break
            }
        }
        if (!sawIend && pos + 12 > bytes.size && pos < bytes.size) {
            // Trailing bytes too short to be a chunk: drop them.
            removed++
        }
        return ExifSanitizeResult(
            bytes = out.toByteArray(),
            removedSegments = removed,
            containerFormat = "PNG"
        )
    }

    private fun stripWebpChunks(bytes: ByteArray): ExifSanitizeResult {
        val out = ByteArrayOutputStream(bytes.size)
        // Reserve 12-byte RIFF header, patched after collecting chunks
        out.write(bytes, 0, 12)
        var pos = 12
        var removed = 0
        val payloadOut = ByteArrayOutputStream(bytes.size)

        while (pos + 8 <= bytes.size) {
            val fourCc = String(bytes, pos, 4, StandardCharsets.US_ASCII)
            val chunkSize = readIntLe(bytes, pos + 4)
            if (chunkSize < 0) break
            val paddedSize = chunkSize + (chunkSize and 1)
            val totalChunkBytes = 8 + paddedSize
            if (pos.toLong() + totalChunkBytes.toLong() > bytes.size.toLong()) {
                // Truncated/lying chunk size: fail closed rather than forwarding an unparsed (possibly EXIF) tail.
                removed++
                break
            }
            if (fourCc == "EXIF" || fourCc == "XMP ") {
                removed++
            } else if (fourCc == "VP8X" && chunkSize >= 10) {
                val copy = bytes.copyOfRange(pos, pos + totalChunkBytes)
                // Clear EXIF (bit 3 = 0x08) and XMP (bit 2 = 0x04) feature flags in VP8X flags byte
                copy[8] = (copy[8].toInt() and 0xF3).toByte()
                payloadOut.write(copy)
            } else {
                payloadOut.write(bytes, pos, totalChunkBytes)
            }
            pos += totalChunkBytes
        }

        val payloadBytes = payloadOut.toByteArray()
        val riffPayloadSize = 4 + payloadBytes.size
        val result = ByteArray(12 + payloadBytes.size)
        System.arraycopy(bytes, 0, result, 0, 12)
        writeIntLe(result, 4, riffPayloadSize)
        System.arraycopy(payloadBytes, 0, result, 12, payloadBytes.size)
        return ExifSanitizeResult(
            bytes = result,
            removedSegments = removed,
            containerFormat = "WEBP"
        )
    }

    private fun readIntBe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeIntLe(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}

/**
 * Hard privacy boundary & sanitizer for AI providers and remote endpoints:
 *
 * 1. **Strictly Off-By-Default + Global Kill Switch:** External Cloud BYOK providers remain
 *    disabled and hidden (`allowByokCloudAi = false`) with zero network calls until opted in, and
 *    can be globally hard-blocked (`hardBlockCloudAi = true`) for Local & Self-Hosted Only mode.
 * 2. **Vault & `.nomedia` Guard:** External non-LAN Cloud BYOK endpoints are blocked for `.nomedia`,
 *    dot-hidden, and privacy-locked vault paths unless unlocked in [PrivacyLockManager] and
 *    explicitly overridden for a single interactive session (batch/auto jobs always skip private items).
 * 3. **In-Memory EXIF/GPS/Serial Stripping & Payload Downscaling:** Outbound non-LAN cloud image
 *    payloads strip EXIF/GPS/serial/XMP/IPTC metadata strictly in memory and downscale oversized
 *    images to provider limits.
 */
class CloudAiPrivacyGuard(
    private val privacyLockManager: PrivacyLockManager? = null,
    private val policyProvider: (() -> CloudByokPolicySnapshot)? = null,
    private val isVaultAccessGrantedProvider: (() -> Boolean)? = null,
    context: Context? = null
) {
    private val appContext = context?.applicationContext

    private val sessionOverrides = ConcurrentHashMap.newKeySet<String>()

    fun grantSingleSessionOverride(itemKey: String) {
        if (itemKey.isNotBlank()) {
            sessionOverrides += itemKey
        }
    }

    fun revokeSingleSessionOverride(itemKey: String) {
        sessionOverrides.remove(itemKey)
    }

    fun clearSessionOverrides() {
        sessionOverrides.clear()
    }

    fun hasSingleSessionOverride(itemKey: String?): Boolean =
        !itemKey.isNullOrBlank() && itemKey in sessionOverrides

    fun currentPolicy(): CloudByokPolicySnapshot =
        policyProvider?.invoke() ?: CloudByokPolicySnapshot(allowByokCloudAi = false, hardBlockCloudAi = false)

    fun isProtectedMediaLocation(
        localPathOrUri: String?,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        requirePrivacyAuth: Boolean = false,
        context: Context? = appContext
    ): Boolean {
        val cleanBucket = bucketId.orEmpty()
        if (cleanBucket.startsWith("hidden:", ignoreCase = true)) return true
        if (cleanBucket.isNotBlank() && cleanBucket in protectedBucketIds) return true

        val rawPath = localPathOrUri.orEmpty().trim()
        if (rawPath.isBlank()) return false

        val candidatePaths = linkedSetOf(
            rawPath,
            runCatching { URLDecoder.decode(rawPath, StandardCharsets.UTF_8.name()) }.getOrDefault(rawPath)
        )
        if (context != null && rawPath.startsWith("content://", ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(
                    Uri.parse(rawPath),
                    arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, "_data"),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        for (colIdx in 0 until cursor.columnCount) {
                            val colVal = runCatching { cursor.getString(colIdx) }.getOrNull()?.trim()
                            if (!colVal.isNullOrBlank()) {
                                candidatePaths += colVal
                            }
                        }
                    }
                }
            }
        }

        for (candidate in candidatePaths) {
            if (candidate.startsWith("hidden:", ignoreCase = true)) return true
            val normalized = candidate.removePrefix("file://").replace('\\', '/')
            val lower = normalized.lowercase(Locale.US)
            if ("/.nomedia" in lower || lower.endsWith(".nomedia")) return true
            if (normalized.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }) {
                return true
            }

            val file = File(normalized)
            if (normalized.startsWith("/") || file.isAbsolute) {
                var dir = if (file.isDirectory) file else file.parentFile
                while (dir != null) {
                    val p = dir.path
                    if (p == "/" || p == "/storage" || p == "/storage/emulated" || p == "/storage/emulated/0") {
                        break
                    }
                    if (dir.name.startsWith(".") && dir.name.length > 1) return true
                    if (runCatching { File(dir, ".nomedia").exists() }.getOrDefault(false)) {
                        return true
                    }
                    dir = dir.parentFile
                }
            }
        }
        return requirePrivacyAuth && cleanBucket in protectedBucketIds
    }

    /**
     * Checks global Cloud BYOK opt-in / kill-switch policy BEFORE any endpoint probe or HTTP call.
     */
    fun evaluateServicePolicy(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig? = null,
        activeConnectionState: TwoTierConnectionState? = null,
        resolvedUrl: String? = null
    ): CloudPrivacyDecision {
        if (!serviceId.isCloudByok) return CloudPrivacyDecision.Allowed
        val policy = currentPolicy()

        val targetIsLan = activeConnectionState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
            isLocalLanUrl(resolvedUrl) ||
            (resolvedUrl.isNullOrBlank() &&
                config != null &&
                config.hasTier1Endpoint &&
                config.tier2HostedUrl.isBlank() &&
                isLocalLanUrl(config.tier1LocalUrl))

        if (targetIsLan) return CloudPrivacyDecision.Allowed

        if (policy.hardBlockCloudAi) {
            return CloudPrivacyDecision.Blocked(
                reason = "Blocked by Local & Self-Hosted Only mode: external Cloud AI is hard-blocked.",
                isProtectedPath = false,
                isGlobalPolicyBlocked = true,
                uiReason = UiText.StringResource(R.string.ai_privacy_blocked_kill_switch)
            )
        }
        if (!policy.allowByokCloudAi) {
            return CloudPrivacyDecision.Blocked(
                reason = "${serviceId.displayName} is disabled by default. Enable 'Allow BYOK Cloud AI' in Settings to permit external cloud requests.",
                isProtectedPath = false,
                isGlobalPolicyBlocked = true,
                uiReason = UiText.StringResource(R.string.ai_privacy_blocked_byok_off, serviceId.displayName)
            )
        }
        return CloudPrivacyDecision.Allowed
    }

    /**
     * Backwards-compatible evaluation covering both global Cloud BYOK policy and item-level
     * `.nomedia` / hidden / biometric-locked folder protection.
     */
    fun evaluateTarget(
        serviceId: RemoteServiceId,
        activeConnectionState: TwoTierConnectionState?,
        localPathOrUri: String?,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        itemSessionKey: String? = localPathOrUri,
        resolvedUrl: String? = null,
        config: RemoteServiceConfig? = null
    ): CloudPrivacyDecision {
        val globalDecision = evaluateServicePolicy(
            serviceId = serviceId,
            config = config,
            activeConnectionState = activeConnectionState,
            resolvedUrl = resolvedUrl
        )
        if (globalDecision is CloudPrivacyDecision.Blocked) {
            return globalDecision
        }

        val isPrivate = isProtectedMediaLocation(
            localPathOrUri = localPathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds
        )
        if (!isPrivate) return CloudPrivacyDecision.Allowed

        val targetsExternalCloud = targetsExternalNonLanEndpoint(
            serviceId = serviceId,
            activeConnectionState = activeConnectionState,
            resolvedUrl = resolvedUrl
        )
        if (!targetsExternalCloud) return CloudPrivacyDecision.Allowed

        if (isBatchOrAutoUpload) {
            return CloudPrivacyDecision.Blocked(
                reason = "Skipped by Cloud Privacy Guard: protected/.nomedia items are never sent to external cloud batch jobs.",
                isProtectedPath = true,
                uiReason = UiText.StringResource(R.string.ai_privacy_blocked_batch_nomedia)
            )
        }

        val isVaultBucket = !bucketId.isNullOrBlank() && bucketId in protectedBucketIds
        val isVaultGranted = isVaultAccessGrantedProvider?.invoke()
            ?: (privacyLockManager?.isUnlocked?.value ?: false)
        if (isVaultBucket && !isVaultGranted) {
            return CloudPrivacyDecision.Blocked(
                reason = "Vault folder is locked. Unlock Private Vault before granting a single-session cloud override.",
                isProtectedPath = true,
                requiresUnlock = true,
                uiReason = UiText.StringResource(R.string.ai_privacy_blocked_vault_locked)
            )
        }

        if (!itemSessionKey.isNullOrBlank() && itemSessionKey in sessionOverrides) {
            return CloudPrivacyDecision.Allowed
        }

        return CloudPrivacyDecision.Blocked(
            reason = "Blocked by Cloud Privacy Guard: item is in a .nomedia / hidden or protected vault folder. Use On-Device ONNX or Tier 1 Local LAN.",
            isProtectedPath = true,
            uiReason = UiText.StringResource(R.string.ai_privacy_blocked_nomedia_item)
        )
    }

    fun targetsExternalNonLanEndpoint(
        serviceId: RemoteServiceId,
        activeConnectionState: TwoTierConnectionState? = null,
        resolvedUrl: String? = null
    ): Boolean = when (serviceId) {
        RemoteServiceId.GEMINI_CLOUD,
        RemoteServiceId.GOOGLE_DRIVE,
        RemoteServiceId.DROPBOX,
        RemoteServiceId.ONEDRIVE,
        RemoteServiceId.BOX -> true
        RemoteServiceId.OPENAI_COMPATIBLE,
        RemoteServiceId.S3 ->
            activeConnectionState != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL &&
                !isLocalLanUrl(resolvedUrl)
        else -> false
    }

    /**
     * Strips sensitive local file paths or GPS coordinates from outbound text prompts sent to Cloud BYOK.
     */
    fun sanitizePromptTextForCloud(
        rawText: String,
        serviceId: RemoteServiceId,
        activeConnectionState: TwoTierConnectionState? = null,
        resolvedUrl: String? = null
    ): String {
        if (!targetsExternalNonLanEndpoint(serviceId, activeConnectionState, resolvedUrl)) {
            return rawText
        }
        return rawText
            .replace(FILE_PATH_REGEX, "[local-file]")
            .replace(GPS_COORD_REGEX, "[redacted-gps]")
            .replace(SERIAL_TAG_REGEX, "$1: [redacted]")
            .trim()
    }

    /**
     * Downscales [bitmap] to [maxEdgePx] / [maxPayloadBytes] and encodes to JPEG/PNG bytes strictly
     * in memory, running [ExifByteSanitizer.stripMetadataInMemory] so zero EXIF/GPS/serial tags escape.
     */
    fun sanitizeBitmapInMemory(
        bitmap: Bitmap,
        preferPng: Boolean = false,
        maxEdgePx: Int = DEFAULT_CLOUD_MAX_EDGE_PX,
        maxPayloadBytes: Long = DEFAULT_CLOUD_MAX_IMAGE_BYTES
    ): SanitizedOutboundImage {
        val (targetW, targetH) = RemoteAiTierLimits.computeClampedDimensions(
            srcWidth = bitmap.width,
            srcHeight = bitmap.height,
            maxEdgePx = maxEdgePx.coerceAtLeast(128)
        )
        var working = if (targetW != bitmap.width || targetH != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }
        var downscaled = working !== bitmap

        try {
            val format = if (preferPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val mime = if (preferPng) "image/png" else "image/jpeg"
            var quality = 90
            var rawEncoded = compressBitmap(working, format, quality)

            if (!preferPng) {
                while (rawEncoded.size > maxPayloadBytes && quality > 45) {
                    quality -= 15
                    rawEncoded = compressBitmap(working, format, quality)
                }
            }

            while (rawEncoded.size > maxPayloadBytes && working.width > 512 && working.height > 512) {
                val nextW = (working.width * 3) / 4
                val nextH = (working.height * 3) / 4
                val nextBitmap = Bitmap.createScaledBitmap(working, nextW.coerceAtLeast(256), nextH.coerceAtLeast(256), true)
                if (working !== bitmap) {
                    working.recycle()
                }
                working = nextBitmap
                downscaled = true
                rawEncoded = compressBitmap(working, format, quality)
            }

            val sanitized = ExifByteSanitizer.stripMetadataInMemory(rawEncoded, mime)
            return SanitizedOutboundImage(
                bytes = sanitized.bytes,
                mimeType = mime,
                width = working.width,
                height = working.height,
                exifMetadataStripped = true,
                removedMetadataSegments = sanitized.removedSegments,
                wasDownscaled = downscaled
            )
        } finally {
            if (working !== bitmap) {
                working.recycle()
            }
        }
    }

    /**
     * Strips EXIF/GPS/serial/XMP/IPTC segments in memory from raw encoded image bytes, and if
     * oversized relative to [maxPayloadBytes] or [maxEdgePx], decodes & re-encodes via Android
     * [BitmapFactory] when running on-device.
     */
    fun sanitizeEncodedBytesInMemory(
        rawBytes: ByteArray,
        mimeType: String? = null,
        maxEdgePx: Int = DEFAULT_CLOUD_MAX_EDGE_PX,
        maxPayloadBytes: Long = DEFAULT_CLOUD_MAX_IMAGE_BYTES
    ): SanitizedOutboundImage {
        val stripped = ExifByteSanitizer.stripMetadataInMemory(rawBytes, mimeType)
        val cleanMime = when {
            !mimeType.isNullOrBlank() -> mimeType
            stripped.containerFormat == "PNG" -> "image/png"
            stripped.containerFormat == "WEBP" -> "image/webp"
            else -> "image/jpeg"
        }

        // Fast path ONLY for formats whose metadata headers were explicitly stripped (never UNKNOWN)
        if (stripped.containerFormat != "UNKNOWN" && stripped.bytes.size <= maxPayloadBytes) {
            val bounds = decodeImageBoundsOrNull(stripped.bytes)
            if (bounds == null || (bounds.first <= maxEdgePx && bounds.second <= maxEdgePx)) {
                return SanitizedOutboundImage(
                    bytes = stripped.bytes,
                    mimeType = cleanMime,
                    width = bounds?.first ?: 0,
                    height = bounds?.second ?: 0,
                    exifMetadataStripped = true,
                    removedMetadataSegments = stripped.removedSegments,
                    wasDownscaled = false
                )
            }
        }

        val decoded = decodeDownsampledBitmapOrNull(stripped.bytes, maxEdgePx)
        if (decoded != null) {
            return try {
                val reencoded = sanitizeBitmapInMemory(
                    bitmap = decoded,
                    preferPng = cleanMime.contains("png", ignoreCase = true),
                    maxEdgePx = maxEdgePx,
                    maxPayloadBytes = maxPayloadBytes
                )
                reencoded.copy(
                    removedMetadataSegments = stripped.removedSegments + reencoded.removedMetadataSegments,
                    wasDownscaled = true
                )
            } finally {
                decoded.recycle()
            }
        }

        if (stripped.containerFormat == "UNKNOWN") {
            throw SecurityException("Unable to strip EXIF metadata from image container before cloud upload.")
        }

        return SanitizedOutboundImage(
            bytes = stripped.bytes,
            mimeType = cleanMime,
            width = 0,
            height = 0,
            exifMetadataStripped = true,
            removedMetadataSegments = stripped.removedSegments,
            wasDownscaled = false
        )
    }

    private fun compressBitmap(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        bitmap.compress(format, quality.coerceIn(10, 100), baos)
        return baos.toByteArray()
    }

    private fun decodeImageBoundsOrNull(bytes: ByteArray): Pair<Int, Int>? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }.getOrNull()

    private fun decodeDownsampledBitmapOrNull(bytes: ByteArray, maxEdgePx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while ((longest / sampleSize) > maxEdgePx * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }.getOrNull()

    companion object {
        const val DEFAULT_CLOUD_MAX_EDGE_PX = 2048
        const val DEFAULT_CLOUD_MAX_IMAGE_BYTES = 18L * 1024L * 1024L

        private val FILE_PATH_REGEX = Regex("""(?i)(file://\S+|/(storage|data|sdcard|mnt)/[^\s"'`]+)""")
        private val GPS_COORD_REGEX = Regex(
            """(?i)(?:\b(?:lat(?:itude)?|lon(?:gitude)?|gps)\s*[:=]\s*[-+]?\d{1,3}\.\d+|[-+]?(?:[1-8]?\d|90)\.\d{4,}\s*,\s*[-+]?(?:1[0-7]\d|[1-9]?\d|180)\.\d{4,})"""
        )
        private val SERIAL_TAG_REGEX = Regex("""(?i)\b(BodySerialNumber|LensSerialNumber|CameraSerialNumber|SerialNumber)\s*[:=]\s*[^\s,;]+""")

        fun badgeFor(
            serviceId: RemoteServiceId?,
            tierState: TwoTierConnectionState? = null,
            modelName: String = ""
        ): AiProviderBadgeInfo {
            val cleanModel = modelName.trim()
            if (serviceId == null) {
                return AiProviderBadgeInfo(
                    tier = AiProviderPrivacyTier.ON_DEVICE,
                    title = if (cleanModel.isNotEmpty()) "On-Device ($cleanModel)" else "On-Device (Offline)",
                    subtitle = "100% offline local inference — zero network traffic",
                    serviceId = null,
                    titleUiText = if (cleanModel.isNotEmpty()) {
                        UiText.StringResource(R.string.ai_privacy_badge_on_device_model, cleanModel)
                    } else {
                        UiText.StringResource(R.string.ai_privacy_badge_on_device_title)
                    },
                    subtitleUiText = UiText.StringResource(R.string.ai_privacy_badge_on_device_sub)
                )
            }
            val modelSuffix = if (cleanModel.isNotEmpty()) " • $cleanModel" else ""
            if (!serviceId.isCloudByok || tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                val tier = if (tierState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && !serviceId.isCloudByok) {
                    AiProviderPrivacyTier.TIER_2_SELF_HOSTED
                } else {
                    AiProviderPrivacyTier.TIER_1_SELF_HOSTED
                }
                val tierPrefix = if (tier == AiProviderPrivacyTier.TIER_1_SELF_HOSTED) {
                    "Tier 1 LAN • ${serviceId.displayName}$modelSuffix"
                } else {
                    "Tier 2 Self-Hosted • ${serviceId.displayName}$modelSuffix"
                }
                val sub = if (tier == AiProviderPrivacyTier.TIER_1_SELF_HOSTED) {
                    "Private local/LAN server — zero third-party cloud uploads"
                } else {
                    "Encrypted Tier 2 self-hosted endpoint"
                }
                return AiProviderBadgeInfo(
                    tier = tier,
                    title = tierPrefix,
                    subtitle = sub,
                    serviceId = serviceId,
                    titleUiText = UiText.StringResource(
                        if (tier == AiProviderPrivacyTier.TIER_1_SELF_HOSTED) {
                            R.string.ai_privacy_badge_local_lan_title
                        } else {
                            R.string.ai_privacy_badge_remote_self_hosted_title
                        },
                        "${serviceId.displayName}$modelSuffix"
                    ),
                    subtitleUiText = UiText.StringResource(
                        if (tier == AiProviderPrivacyTier.TIER_1_SELF_HOSTED) {
                            R.string.ai_privacy_badge_local_lan_sub
                        } else {
                            R.string.ai_privacy_badge_remote_self_hosted_sub
                        }
                    )
                )
            }
            return AiProviderBadgeInfo(
                tier = AiProviderPrivacyTier.EXTERNAL_CLOUD_BYOK,
                title = "Cloud BYOK • ${serviceId.displayName}$modelSuffix",
                subtitle = "Opt-in external API • EXIF/GPS/serials stripped in memory",
                serviceId = serviceId,
                titleUiText = UiText.StringResource(
                    R.string.ai_privacy_badge_cloud_title,
                    "${serviceId.displayName}$modelSuffix"
                ),
                subtitleUiText = UiText.StringResource(R.string.ai_privacy_badge_cloud_sub)
            )
        }

        fun isLocalLanUrl(rawUrl: String?): Boolean {
            val clean = rawUrl?.trim().orEmpty()
            if (clean.isEmpty()) return false
            val uri = runCatching { URI(clean) }.getOrNull() ?: return false
            val host = uri.host?.trim()?.lowercase(Locale.US)?.trim('[', ']') ?: return false
            if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) {
                return true
            }
            // Literal IPv4 / IPv6 LAN check without triggering DNS lookup
            return runCatching {
                if (!host.any { it.isLetter() } || host.contains(':')) {
                    val addr = InetAddress.getByName(host)
                    isLanAddress(addr)
                } else {
                    false
                }
            }.getOrDefault(false)
        }

        private fun isLanAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
            if (addr is Inet6Address) {
                val b0 = addr.address[0].toInt() and 0xFF
                return (b0 and 0xFE) == 0xFC // Unique Local Address fc00::/7
            }
            if (addr is Inet4Address) {
                val b = addr.address
                val o0 = b[0].toInt() and 0xFF
                val o1 = b[1].toInt() and 0xFF
                return o0 == 10 ||
                    o0 == 127 ||
                    (o0 == 172 && o1 in 16..31) ||
                    (o0 == 192 && o1 == 168) ||
                    (o0 == 169 && o1 == 254)
            }
            return false
        }
    }
}
