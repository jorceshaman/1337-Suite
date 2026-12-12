package com.danielsapps.suite1337.core.ai.remote

import android.graphics.Bitmap
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

class RemoteAiNotConfiguredException(
    val serviceId: RemoteServiceId,
    message: String
) : IOException(message)

class RemoteAiUnreachableException(
    val serviceId: RemoteServiceId,
    message: String
) : IOException(message)

class RemoteAiPrivacyBlockedException(
    val serviceId: RemoteServiceId,
    message: String,
    val requiresUnlock: Boolean = false,
    val isGlobalPolicyBlocked: Boolean = false
) : IOException(message)

class RemoteAiQuotaExceededException(
    val serviceId: RemoteServiceId,
    message: String,
    val capMetric: String = "quota",
    val usedValue: Long = 0L,
    val capValue: Long = 0L
) : IOException(message)

class RemoteAiPayloadTooLargeException(
    val serviceId: RemoteServiceId,
    val payloadBytes: Long,
    val ceilingBytes: Long,
    val deferredForTier1: Boolean,
    message: String
) : IOException(message)

class RemoteAiHttpException(
    val serviceId: RemoteServiceId,
    val statusCode: Int,
    override val message: String,
    val responseBody: String = "",
    val isRetryable: Boolean = statusCode == 408 || statusCode == 429 || statusCode >= 500,
    val retryAfterSeconds: Long? = null
) : IOException(message)

/**
 * Cooperative + socket-level cancellation token shared across [RemoteAiClient] and HTTP transport
 * calls so cancelling an in-flight inference aborts active sockets immediately.
 */
class RemoteAiCancellationToken {
    private val cancelled = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            listeners.forEach { listener ->
                runCatching { listener() }
            }
            listeners.clear()
        }
    }

    fun onCancel(listener: () -> Unit): AutoCloseable {
        if (cancelled.get()) {
            runCatching { listener() }
            return AutoCloseable { }
        }
        listeners.add(listener)
        if (cancelled.get()) {
            listeners.remove(listener)
            runCatching { listener() }
            return AutoCloseable { }
        }
        return AutoCloseable { listeners.remove(listener) }
    }

    fun throwIfCancelled() {
        if (cancelled.get()) {
            throw CancellationException("Remote AI request cancelled")
        }
    }
}

/**
 * Tier-aware resolution and payload caps enforced by [RemoteAiClient].
 * Tier 1 LAN GPU hosts accept up to 4096px edge / 64 MiB payloads, whereas Tier 2 Hosted
 * domains clamp images to 2048px edge / 20 MiB to preserve bandwidth and tunnel stability.
 */
object RemoteAiTierLimits {
    const val TIER_1_MAX_IMAGE_EDGE_PX = 4096
    const val TIER_2_MAX_IMAGE_EDGE_PX = 2048

    fun maxImageEdgeForTier(tierState: TwoTierConnectionState): Int =
        if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
            TIER_1_MAX_IMAGE_EDGE_PX
        } else {
            TIER_2_MAX_IMAGE_EDGE_PX
        }

    fun maxPayloadBytesFor(
        serviceId: RemoteServiceId,
        tierState: TwoTierConnectionState
    ): Long? = ServiceTransferPolicy.payloadCeilingBytes(serviceId, tierState)

    fun computeClampedDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxEdgePx: Int
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val safeCap = maxEdgePx.coerceAtLeast(64)
        val longest = max(safeW, safeH)
        if (longest <= safeCap) return safeW to safeH
        val scale = safeCap.toFloat() / longest.toFloat()
        val outW = (safeW * scale).roundToInt().coerceAtLeast(1)
        val outH = (safeH * scale).roundToInt().coerceAtLeast(1)
        return outW to outH
    }

    fun clampBitmapForTier(
        bitmap: Bitmap,
        tierState: TwoTierConnectionState,
        maxEdgeOverridePx: Int? = null
    ): Bitmap {
        val cap = maxEdgeOverridePx?.coerceAtLeast(64) ?: maxImageEdgeForTier(tierState)
        val (targetW, targetH) = computeClampedDimensions(bitmap.width, bitmap.height, cap)
        if (targetW == bitmap.width && targetH == bitmap.height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}

data class ResolvedRemoteAiEndpoint(
    val serviceId: RemoteServiceId,
    val config: RemoteServiceConfig,
    val baseUrl: String,
    val tierState: TwoTierConnectionState,
    val latencyMs: Long?,
    val maxPayloadBytes: Long?,
    val maxImageEdgePx: Int,
    val connectTimeoutMs: Int,
    val readTimeoutMs: Int,
    val streamBufferBytes: Int
)

sealed interface MultipartPart {
    data class TextField(
        val name: String,
        val value: String
    ) : MultipartPart

    data class BinaryFile(
        val fieldName: String,
        val fileName: String,
        val mimeType: String,
        val bytes: ByteArray
    ) : MultipartPart {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BinaryFile) return false
            return fieldName == other.fieldName &&
                fileName == other.fileName &&
                mimeType == other.mimeType &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = fieldName.hashCode()
            result = 31 * result + fileName.hashCode()
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    data class StreamFile(
        val fieldName: String,
        val fileName: String,
        val mimeType: String,
        val contentLength: Long,
        val openStream: () -> InputStream
    ) : MultipartPart
}

data class RemoteAiHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val contentType: String?,
    val bodyBytes: ByteArray,
    val resolvedTier: TwoTierConnectionState,
    val resolvedBaseUrl: String,
    val elapsedMs: Long
) {
    val bodyText: String
        get() = String(bodyBytes, StandardCharsets.UTF_8)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RemoteAiHttpResponse) return false
        return statusCode == other.statusCode &&
            headers == other.headers &&
            contentType == other.contentType &&
            bodyBytes.contentEquals(other.bodyBytes) &&
            resolvedTier == other.resolvedTier &&
            resolvedBaseUrl == other.resolvedBaseUrl &&
            elapsedMs == other.elapsedMs
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + headers.hashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + bodyBytes.contentHashCode()
        result = 31 * result + resolvedTier.hashCode()
        result = 31 * result + resolvedBaseUrl.hashCode()
        result = 31 * result + elapsedMs.hashCode()
        return result
    }
}
