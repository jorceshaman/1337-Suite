package com.danielsapps.suite1337.core.remote.policy

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.math.min
import kotlin.math.pow

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD,
    AI_REQUEST
}

data class ActiveSlotSnapshot(
    val serviceId: RemoteServiceId,
    val activeSlots: Int,
    val maxSlots: Int
)

/**
 * Simple sliding-window token-bucket rate limiter for configurable BYOK RPM pacing.
 */
class TokenBucketRateLimiter(
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val recentTimestamps = ArrayDeque<Long>()

    suspend fun acquire(rpmLimit: Int) {
        val safeRpm = rpmLimit.coerceIn(1, 600)
        while (true) {
            var waitMs = 0L
            mutex.withLock {
                val now = clockMs()
                val windowStart = now - 60_000L
                while (recentTimestamps.isNotEmpty() && recentTimestamps.first() <= windowStart) {
                    recentTimestamps.removeFirst()
                }
                if (recentTimestamps.size < safeRpm) {
                    recentTimestamps.addLast(now)
                    return
                }
                val oldest = recentTimestamps.first()
                waitMs = (oldest + 60_000L - now).coerceAtLeast(25L)
            }
            delay(waitMs)
        }
    }
}

/**
 * Enforces per-service concurrency semaphores, chunk & payload ceilings, SMB buffer clamping,
 * Immich Tier 2 large-upload deferral, BYOK RPM pacing, and exponential `403`/`429` backoff.
 */
class ServiceTransferPolicy(
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val driveUploadSemaphore = Semaphore(DRIVE_UPLOAD_SLOTS)
    private val driveDownloadSemaphore = Semaphore(DRIVE_DOWNLOAD_SLOTS)

    private val dropboxUploadSemaphore = Semaphore(DROPBOX_UPLOAD_SLOTS)
    private val dropboxDownloadSemaphore = Semaphore(DROPBOX_DOWNLOAD_SLOTS)

    private val oneDriveUploadSemaphore = Semaphore(ONEDRIVE_UPLOAD_SLOTS)
    private val oneDriveDownloadSemaphore = Semaphore(ONEDRIVE_DOWNLOAD_SLOTS)

    private val boxUploadSemaphore = Semaphore(BOX_UPLOAD_SLOTS)
    private val boxDownloadSemaphore = Semaphore(BOX_DOWNLOAD_SLOTS)

    private val s3UploadSemaphore = Semaphore(S3_UPLOAD_SLOTS)
    private val s3DownloadSemaphore = Semaphore(S3_DOWNLOAD_SLOTS)

    private val immichSmallUploadSemaphore = Semaphore(IMMICH_SMALL_UPLOAD_SLOTS)
    private val immichLargeUploadSemaphore = Semaphore(IMMICH_LARGE_UPLOAD_SLOTS)
    private val immichDownloadSemaphore = Semaphore(IMMICH_DOWNLOAD_SLOTS)

    private val smbSessionSemaphores = ConcurrentHashMap<String, Semaphore>()
    internal val smbTransferSemaphores = ConcurrentHashMap<String, Semaphore>()

    internal fun smbTransferSemaphoreFor(sessionKey: String): Semaphore {
        val canonKey = canonicalSessionKey(RemoteServiceId.SMB, sessionKey)
        return smbTransferSemaphores.getOrPut(canonKey) { Semaphore(SMB_TRANSFER_WORKER_SLOTS) }
    }

    internal fun recordExternalSlotAcquire(serviceId: RemoteServiceId, maxSlots: Int) =
        incrementActiveSlotSync(serviceId, maxSlots)

    internal fun recordExternalSlotRelease(serviceId: RemoteServiceId, maxSlots: Int) =
        decrementActiveSlotSync(serviceId, maxSlots)
    private val sftpSessionSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val ftpsSessionSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val webDavUploadSemaphore = Semaphore(WEBDAV_UPLOAD_SLOTS)
    private val webDavDownloadSemaphore = Semaphore(WEBDAV_DOWNLOAD_SLOTS)
    private val nextcloudUploadSemaphore = Semaphore(NEXTCLOUD_UPLOAD_SLOTS)
    private val nextcloudDownloadSemaphore = Semaphore(NEXTCLOUD_DOWNLOAD_SLOTS)
    private val navidromeDownloadSemaphore = Semaphore(NAVIDROME_DOWNLOAD_SLOTS)
    private val jellyfinDownloadSemaphore = Semaphore(JELLYFIN_DOWNLOAD_SLOTS)
    private val audiobookshelfDownloadSemaphore = Semaphore(AUDIOBOOKSHELF_DOWNLOAD_SLOTS)
    private val gpodderSyncSemaphore = Semaphore(GPODDER_SYNC_SLOTS)
    private val listenBrainzScrobbleSemaphore = Semaphore(LISTENBRAINZ_SCROBBLE_SLOTS)
    private val paperlessNgxSemaphore = Semaphore(PAPERLESS_NGX_SLOTS)
    private val opdsDownloadSemaphore = Semaphore(OPDS_DOWNLOAD_SLOTS)
    private val gpuHostSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val byokSemaphores = ConcurrentHashMap<RemoteServiceId, Semaphore>()
    private val byokRateLimiters = ConcurrentHashMap<RemoteServiceId, TokenBucketRateLimiter>()

    private val activeSlotCounts = ConcurrentHashMap<RemoteServiceId, Int>()
    private val slotCountsLock = Any()

    private val _activeSlotsFlow = MutableStateFlow(defaultSlotMap())
    val activeSlotsFlow: StateFlow<Map<RemoteServiceId, ActiveSlotSnapshot>> = _activeSlotsFlow.asStateFlow()

    private data class HeldPermitScope(
        val policy: ServiceTransferPolicy,
        val semaphore: Semaphore
    )

    private class HeldPermitsContext(
        val scopes: Set<HeldPermitScope>
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<HeldPermitsContext>
    }

    inner class TransferPermit internal constructor(
        private val serviceId: RemoteServiceId,
        private val semaphore: Semaphore,
        private val maxSlots: Int,
        private val reentrantNoOp: Boolean = false
    ) : Closeable {
        private val released = AtomicBoolean(false)

        override fun close() {
            if (reentrantNoOp) return
            if (released.compareAndSet(false, true)) {
                try {
                    semaphore.release()
                } finally {
                    decrementActiveSlotSync(serviceId, maxSlots)
                }
            }
        }
    }

    suspend fun acquirePermit(
        serviceId: RemoteServiceId,
        direction: TransferDirection,
        sizeBytes: Long = 0L,
        sessionKey: String = serviceId.id,
        rpmLimit: Int = 15
    ): TransferPermit {
        val (semaphore, reportedMaxSlots) = resolveSemaphoreAndMax(serviceId, direction, sizeBytes, sessionKey)
        val heldScope = HeldPermitScope(this, semaphore)
        val existingScopes = currentCoroutineContext()[HeldPermitsContext]?.scopes.orEmpty()
        if (heldScope in existingScopes) {
            return TransferPermit(serviceId, semaphore, reportedMaxSlots, reentrantNoOp = true)
        }

        if (serviceId.isCloudByok) {
            if (direction == TransferDirection.AI_REQUEST) {
                val limiter = byokRateLimiters.getOrPut(serviceId) { TokenBucketRateLimiter(clockMs) }
                limiter.acquire(rpmLimit)
            }
        }

        semaphore.acquire()
        try {
            incrementActiveSlotSync(serviceId, reportedMaxSlots)
        } catch (t: Throwable) {
            semaphore.release()
            throw t
        }
        return TransferPermit(serviceId, semaphore, reportedMaxSlots)
    }

    suspend fun <T> withTransferPermit(
        serviceId: RemoteServiceId,
        direction: TransferDirection,
        sizeBytes: Long = 0L,
        sessionKey: String = serviceId.id,
        rpmLimit: Int = 15,
        block: suspend () -> T
    ): T {
        val (semaphore, _) = resolveSemaphoreAndMax(serviceId, direction, sizeBytes, sessionKey)
        val heldScope = HeldPermitScope(this, semaphore)
        val existingScopes = currentCoroutineContext()[HeldPermitsContext]?.scopes.orEmpty()
        if (heldScope in existingScopes) {
            return block()
        }

        val permit = acquirePermit(
            serviceId = serviceId,
            direction = direction,
            sizeBytes = sizeBytes,
            sessionKey = sessionKey,
            rpmLimit = rpmLimit
        )
        return try {
            val nextBase: CoroutineContext = HeldPermitsContext(existingScopes + heldScope)
            val nextContext: CoroutineContext = if (serviceId == RemoteServiceId.SMB) {
                val canonKey = canonicalSessionKey(serviceId, sessionKey)
                val existingToken = currentCoroutineContext()[com.danielsapps.suite1337.core.remote.smb.SmbTransferSlotHeldToken]
                val nextToken = existingToken?.plus(this, canonKey)
                    ?: com.danielsapps.suite1337.core.remote.smb.SmbTransferSlotHeldToken(
                        heldServerKeys = setOf(canonKey),
                        policiesHoldingAnySmbPermit = setOf(this)
                    )
                nextBase + nextToken
            } else {
                nextBase
            }
            withContext(nextContext) {
                block()
            }
        } finally {
            permit.close()
        }
    }

    private fun resolveSemaphoreAndMax(
        serviceId: RemoteServiceId,
        direction: TransferDirection,
        sizeBytes: Long,
        sessionKey: String
    ): Pair<Semaphore, Int> {
        return when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE -> when (direction) {
                TransferDirection.UPLOAD -> driveUploadSemaphore to DRIVE_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> driveDownloadSemaphore to DRIVE_DOWNLOAD_SLOTS
            }
            RemoteServiceId.DROPBOX -> when (direction) {
                TransferDirection.UPLOAD -> dropboxUploadSemaphore to DROPBOX_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> dropboxDownloadSemaphore to DROPBOX_DOWNLOAD_SLOTS
            }
            RemoteServiceId.ONEDRIVE -> when (direction) {
                TransferDirection.UPLOAD -> oneDriveUploadSemaphore to ONEDRIVE_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> oneDriveDownloadSemaphore to ONEDRIVE_DOWNLOAD_SLOTS
            }
            RemoteServiceId.BOX -> when (direction) {
                TransferDirection.UPLOAD -> boxUploadSemaphore to BOX_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> boxDownloadSemaphore to BOX_DOWNLOAD_SLOTS
            }
            RemoteServiceId.S3 -> when (direction) {
                TransferDirection.UPLOAD -> s3UploadSemaphore to S3_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> s3DownloadSemaphore to S3_DOWNLOAD_SLOTS
            }
            RemoteServiceId.IMMICH -> when (direction) {
                TransferDirection.UPLOAD -> {
                    if (sizeBytes >= IMMICH_LARGE_THRESHOLD_BYTES) {
                        immichLargeUploadSemaphore to IMMICH_LARGE_UPLOAD_SLOTS
                    } else {
                        immichSmallUploadSemaphore to IMMICH_SMALL_UPLOAD_SLOTS
                    }
                }
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> immichDownloadSemaphore to IMMICH_DOWNLOAD_SLOTS
            }
            RemoteServiceId.SMB -> {
                val canonKey = canonicalSessionKey(serviceId, sessionKey)
                val sem = smbSessionSemaphores.getOrPut(canonKey) {
                    Semaphore(SMB_SESSION_SLOTS)
                }
                sem to SMB_SESSION_SLOTS
            }
            RemoteServiceId.SFTP -> {
                val canonKey = canonicalSessionKey(serviceId, sessionKey)
                val sem = sftpSessionSemaphores.getOrPut(canonKey) {
                    Semaphore(SFTP_SESSION_SLOTS)
                }
                sem to SFTP_SESSION_SLOTS
            }
            RemoteServiceId.FTPS -> {
                val canonKey = canonicalSessionKey(serviceId, sessionKey)
                val sem = ftpsSessionSemaphores.getOrPut(canonKey) {
                    Semaphore(FTPS_SESSION_SLOTS)
                }
                sem to FTPS_SESSION_SLOTS
            }
            RemoteServiceId.WEBDAV -> when (direction) {
                TransferDirection.UPLOAD -> webDavUploadSemaphore to WEBDAV_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD,
                TransferDirection.AI_REQUEST -> webDavDownloadSemaphore to WEBDAV_DOWNLOAD_SLOTS
            }
            RemoteServiceId.NEXTCLOUD -> when (direction) {
                TransferDirection.UPLOAD -> nextcloudUploadSemaphore to NEXTCLOUD_UPLOAD_SLOTS
                TransferDirection.DOWNLOAD -> nextcloudDownloadSemaphore to NEXTCLOUD_DOWNLOAD_SLOTS
                TransferDirection.AI_REQUEST -> {
                    val canonKey = canonicalSessionKey(serviceId, sessionKey)
                    val sem = gpuHostSemaphores.getOrPut(canonKey) {
                        Semaphore(GPU_HOST_SLOTS)
                    }
                    sem to GPU_HOST_SLOTS
                }
            }
            RemoteServiceId.NAVIDROME -> navidromeDownloadSemaphore to NAVIDROME_DOWNLOAD_SLOTS
            RemoteServiceId.JELLYFIN -> jellyfinDownloadSemaphore to JELLYFIN_DOWNLOAD_SLOTS
            RemoteServiceId.AUDIOBOOKSHELF -> audiobookshelfDownloadSemaphore to AUDIOBOOKSHELF_DOWNLOAD_SLOTS
            RemoteServiceId.GPODDER -> gpodderSyncSemaphore to GPODDER_SYNC_SLOTS
            RemoteServiceId.LISTENBRAINZ -> listenBrainzScrobbleSemaphore to LISTENBRAINZ_SCROBBLE_SLOTS
            RemoteServiceId.PAPERLESS_NGX -> paperlessNgxSemaphore to PAPERLESS_NGX_SLOTS
            RemoteServiceId.OPDS -> opdsDownloadSemaphore to OPDS_DOWNLOAD_SLOTS
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER -> {
                val canonKey = canonicalGpuHostKey(serviceId, sessionKey)
                val sem = gpuHostSemaphores.getOrPut(canonKey) {
                    Semaphore(GPU_HOST_SLOTS)
                }
                sem to GPU_HOST_SLOTS
            }
            RemoteServiceId.OPENAI_COMPATIBLE,
            RemoteServiceId.GEMINI_CLOUD -> {
                val sem = byokSemaphores.getOrPut(serviceId) { Semaphore(BYOK_SLOTS) }
                sem to BYOK_SLOTS
            }
        }
    }

    private fun incrementActiveSlotSync(serviceId: RemoteServiceId, maxSlots: Int) {
        synchronized(slotCountsLock) {
            val next = (activeSlotCounts[serviceId] ?: 0) + 1
            activeSlotCounts[serviceId] = next
            _activeSlotsFlow.update { map ->
                map + (serviceId to ActiveSlotSnapshot(serviceId, next, maxSlots))
            }
        }
    }

    private fun decrementActiveSlotSync(serviceId: RemoteServiceId, maxSlots: Int) {
        synchronized(slotCountsLock) {
            val next = ((activeSlotCounts[serviceId] ?: 1) - 1).coerceAtLeast(0)
            activeSlotCounts[serviceId] = next
            val defaultMax = defaultMaxSlotsFor(serviceId)
            _activeSlotsFlow.update { map ->
                map + (serviceId to ActiveSlotSnapshot(serviceId, next, if (next == 0) defaultMax else maxSlots))
            }
        }
    }

    companion object {
        // Google Drive policy
        const val DRIVE_UPLOAD_SLOTS = 2
        const val DRIVE_DOWNLOAD_SLOTS = 3
        const val DRIVE_CHUNK_THRESHOLD_BYTES = 5L * 1024L * 1024L
        const val DRIVE_RESUMABLE_CHUNK_BYTES = 8L * 1024L * 1024L
        const val DRIVE_SESSION_URI_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        const val DRIVE_24H_UPLOAD_CAP_BYTES = 730L * 1024L * 1024L * 1024L

        // Dropbox policy
        const val DROPBOX_UPLOAD_SLOTS = 2
        const val DROPBOX_DOWNLOAD_SLOTS = 3
        const val DROPBOX_CHUNK_THRESHOLD_BYTES = 8L * 1024L * 1024L
        const val DROPBOX_CHUNK_BYTES = 8L * 1024L * 1024L

        // Microsoft OneDrive policy (Graph upload sessions require multiples of 320 KiB)
        const val ONEDRIVE_UPLOAD_SLOTS = 2
        const val ONEDRIVE_DOWNLOAD_SLOTS = 3
        const val ONEDRIVE_CHUNK_THRESHOLD_BYTES = 4L * 1024L * 1024L
        const val ONEDRIVE_CHUNK_BYTES = 32L * 320L * 1024L // 10 MiB

        // Box REST v2.0 policy (chunked upload sessions required >= 20 MB)
        const val BOX_UPLOAD_SLOTS = 2
        const val BOX_DOWNLOAD_SLOTS = 3
        const val BOX_CHUNK_THRESHOLD_BYTES = 20L * 1024L * 1024L

        // S3-Compatible Object Storage policy
        const val S3_UPLOAD_SLOTS = 3
        const val S3_DOWNLOAD_SLOTS = 4
        const val S3_MULTIPART_THRESHOLD_BYTES = 8L * 1024L * 1024L
        const val S3_MULTIPART_PART_BYTES = 8L * 1024L * 1024L

        // Immich policy
        const val IMMICH_SMALL_UPLOAD_SLOTS = 3
        const val IMMICH_LARGE_UPLOAD_SLOTS = 1
        const val IMMICH_DOWNLOAD_SLOTS = 3
        const val IMMICH_LARGE_THRESHOLD_BYTES = 50L * 1024L * 1024L
        const val IMMICH_LARGE_READ_TIMEOUT_MS = 300_000L
        const val IMMICH_TIER_2_CEILING_BYTES = 95L * 1024L * 1024L

        // SMB policy (8 session slots keep 6 photo + 2 video remote thumbnails unblocked alongside transfers)
        const val SMB_SESSION_SLOTS = 8
        const val SMB_TRANSFER_WORKER_SLOTS = 2
        const val SMB_DEFAULT_BUFFER_BYTES = 1024 * 1024

        // Dual-lane remote thumbnail concurrency ceilings (isolated from interactive listDirectory & playback)
        const val REMOTE_THUMB_PHOTO_SLOTS = 6
        const val REMOTE_THUMB_VIDEO_SLOTS = 2
        const val REMOTE_THUMB_MAX_CONCURRENT_SLOTS = REMOTE_THUMB_PHOTO_SLOTS + REMOTE_THUMB_VIDEO_SLOTS

        // SFTP / FTPS / WebDAV policy
        const val SFTP_SESSION_SLOTS = 3
        const val FTPS_SESSION_SLOTS = 2
        const val WEBDAV_UPLOAD_SLOTS = 2
        const val WEBDAV_DOWNLOAD_SLOTS = 3
        const val WEBDAV_CHUNK_THRESHOLD_BYTES = 10L * 1024L * 1024L
        const val WEBDAV_CHUNK_SIZE_BYTES = 10L * 1024L * 1024L
        const val NEXTCLOUD_UPLOAD_SLOTS = 2
        const val NEXTCLOUD_DOWNLOAD_SLOTS = 3
        const val NEXTCLOUD_CHUNK_THRESHOLD_BYTES = 10L * 1024L * 1024L
        const val NEXTCLOUD_CHUNK_SIZE_BYTES = 10L * 1024L * 1024L

        // Navidrome / OpenSubsonic offline pin & Music/1337 Suite download slots
        const val NAVIDROME_DOWNLOAD_SLOTS = 3

        // Jellyfin / Emby offline video pin & DCIM/1337 Suite download slots
        const val JELLYFIN_DOWNLOAD_SLOTS = 2

        // Audiobookshelf offline pin, gPodder sync & ListenBrainz scrobbling slots
        const val AUDIOBOOKSHELF_DOWNLOAD_SLOTS = 2
        const val GPODDER_SYNC_SLOTS = 2
        const val LISTENBRAINZ_SCROBBLE_SLOTS = 1

        // Paperless-ngx document archive & OPDS catalog download slots
        const val PAPERLESS_NGX_SLOTS = 2
        const val OPDS_DOWNLOAD_SLOTS = 2

        // IOPaint / SnapOtter GPU host policy
        const val GPU_HOST_SLOTS = 1
        const val GPU_TIER_1_CEILING_BYTES = 64L * 1024L * 1024L
        const val GPU_TIER_2_CEILING_BYTES = 20L * 1024L * 1024L

        // BYOK Cloud / OpenAI-Compatible & Self-Hosted LLM policy
        const val SELF_HOSTED_LLM_SLOTS = 2
        const val BYOK_SLOTS = 2
        const val BYOK_TIER_1_CEILING_BYTES = 50L * 1024L * 1024L
        const val BYOK_TIER_2_CEILING_BYTES = 20L * 1024L * 1024L

        fun maxConcurrentWorkersFor(
            serviceId: RemoteServiceId?,
            isUpload: Boolean = true
        ): Int = when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE -> if (isUpload) DRIVE_UPLOAD_SLOTS else DRIVE_DOWNLOAD_SLOTS
            RemoteServiceId.DROPBOX -> if (isUpload) DROPBOX_UPLOAD_SLOTS else DROPBOX_DOWNLOAD_SLOTS
            RemoteServiceId.ONEDRIVE -> if (isUpload) ONEDRIVE_UPLOAD_SLOTS else ONEDRIVE_DOWNLOAD_SLOTS
            RemoteServiceId.BOX -> if (isUpload) BOX_UPLOAD_SLOTS else BOX_DOWNLOAD_SLOTS
            RemoteServiceId.S3 -> if (isUpload) S3_UPLOAD_SLOTS else S3_DOWNLOAD_SLOTS
            RemoteServiceId.IMMICH -> if (isUpload) IMMICH_SMALL_UPLOAD_SLOTS else IMMICH_DOWNLOAD_SLOTS
            RemoteServiceId.SMB -> if (isUpload) SMB_TRANSFER_WORKER_SLOTS else SMB_SESSION_SLOTS
            RemoteServiceId.SFTP -> SFTP_SESSION_SLOTS
            RemoteServiceId.FTPS -> FTPS_SESSION_SLOTS
            RemoteServiceId.WEBDAV -> if (isUpload) WEBDAV_UPLOAD_SLOTS else WEBDAV_DOWNLOAD_SLOTS
            RemoteServiceId.NEXTCLOUD -> if (isUpload) NEXTCLOUD_UPLOAD_SLOTS else NEXTCLOUD_DOWNLOAD_SLOTS
            RemoteServiceId.NAVIDROME -> NAVIDROME_DOWNLOAD_SLOTS
            RemoteServiceId.JELLYFIN -> JELLYFIN_DOWNLOAD_SLOTS
            RemoteServiceId.AUDIOBOOKSHELF -> AUDIOBOOKSHELF_DOWNLOAD_SLOTS
            RemoteServiceId.GPODDER -> GPODDER_SYNC_SLOTS
            RemoteServiceId.LISTENBRAINZ -> LISTENBRAINZ_SCROBBLE_SLOTS
            RemoteServiceId.PAPERLESS_NGX -> PAPERLESS_NGX_SLOTS
            RemoteServiceId.OPDS -> OPDS_DOWNLOAD_SLOTS
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER -> GPU_HOST_SLOTS
            RemoteServiceId.OPENAI_COMPATIBLE,
            RemoteServiceId.GEMINI_CLOUD -> BYOK_SLOTS
            null -> 2
        }

        fun canonicalSessionKey(serviceId: RemoteServiceId, rawKeyOrUrl: String?): String {
            val cleaned = rawKeyOrUrl?.trim().orEmpty()
            if (cleaned.isBlank() ||
                cleaned.equals(serviceId.id, ignoreCase = true) ||
                cleaned.equals("${serviceId.id}_primary", ignoreCase = true) ||
                cleaned == "${serviceId.id}:"
            ) {
                return serviceId.id
            }
            val withoutPrefix = cleaned.removePrefix("${serviceId.id}:")
            val candidateUri = if ("://" in withoutPrefix || withoutPrefix.startsWith("//")) {
                withoutPrefix
            } else if (withoutPrefix.contains(':')) {
                "http://$withoutPrefix"
            } else {
                withoutPrefix
            }
            val uri = runCatching { URI(candidateUri) }.getOrNull()
            val loose = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(withoutPrefix)
            val host = uri?.host?.lowercase()?.takeIf { it.isNotBlank() }
                ?: loose?.host?.removeSurrounding("[", "]")?.lowercase()?.takeIf { it.isNotBlank() }
            if (host != null) {
                val parsedPort = uri?.port?.takeIf { it > 0 } ?: loose?.port?.takeIf { it > 0 }
                val port = if (parsedPort != null) ":$parsedPort" else ""
                return "${serviceId.id}:$host$port"
            }
            return "${serviceId.id}:${withoutPrefix.lowercase()}"
        }

        /**
         * Shared host-level `1/1` GPU mutex key across IOPaint, SnapOtter, ComfyUI, SD WebUI/Forge,
         * Ollama/LLM, and faster-whisper so concurrent jobs targeting the same physical GPU host serialize.
         */
        fun canonicalGpuHostKey(serviceId: RemoteServiceId, rawKeyOrUrl: String?): String {
            val cleaned = rawKeyOrUrl?.trim().orEmpty()
            val withoutPrefix = cleaned.removePrefix("${serviceId.id}:")
            val candidateUri = when {
                "://" in withoutPrefix || withoutPrefix.startsWith("//") -> withoutPrefix
                withoutPrefix.contains(':') -> "http://$withoutPrefix"
                else -> withoutPrefix
            }
            val uri = runCatching { URI(candidateUri) }.getOrNull()
            val loose = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(withoutPrefix)
            val host = uri?.host?.lowercase()?.takeIf { it.isNotBlank() }
                ?: loose?.host?.removeSurrounding("[", "]")?.lowercase()?.takeIf { it.isNotBlank() }
            return if (host != null) {
                "gpu_host:$host"
            } else {
                "gpu_host:${canonicalSessionKey(serviceId, rawKeyOrUrl)}"
            }
        }

        fun defaultMaxSlotsFor(serviceId: RemoteServiceId): Int = when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE -> DRIVE_UPLOAD_SLOTS
            RemoteServiceId.DROPBOX -> DROPBOX_UPLOAD_SLOTS
            RemoteServiceId.ONEDRIVE -> ONEDRIVE_UPLOAD_SLOTS
            RemoteServiceId.BOX -> BOX_UPLOAD_SLOTS
            RemoteServiceId.S3 -> S3_UPLOAD_SLOTS
            RemoteServiceId.IMMICH -> IMMICH_SMALL_UPLOAD_SLOTS
            RemoteServiceId.SMB -> SMB_SESSION_SLOTS
            RemoteServiceId.SFTP -> SFTP_SESSION_SLOTS
            RemoteServiceId.FTPS -> FTPS_SESSION_SLOTS
            RemoteServiceId.WEBDAV -> WEBDAV_UPLOAD_SLOTS
            RemoteServiceId.NEXTCLOUD -> NEXTCLOUD_UPLOAD_SLOTS
            RemoteServiceId.NAVIDROME -> NAVIDROME_DOWNLOAD_SLOTS
            RemoteServiceId.JELLYFIN -> JELLYFIN_DOWNLOAD_SLOTS
            RemoteServiceId.AUDIOBOOKSHELF -> AUDIOBOOKSHELF_DOWNLOAD_SLOTS
            RemoteServiceId.GPODDER -> GPODDER_SYNC_SLOTS
            RemoteServiceId.LISTENBRAINZ -> LISTENBRAINZ_SCROBBLE_SLOTS
            RemoteServiceId.PAPERLESS_NGX -> PAPERLESS_NGX_SLOTS
            RemoteServiceId.OPDS -> OPDS_DOWNLOAD_SLOTS
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER -> GPU_HOST_SLOTS
            RemoteServiceId.OPENAI_COMPATIBLE,
            RemoteServiceId.GEMINI_CLOUD -> BYOK_SLOTS
        }

        fun payloadCeilingBytes(
            serviceId: RemoteServiceId,
            connectionState: TwoTierConnectionState?
        ): Long? {
            return when (serviceId) {
                RemoteServiceId.IMMICH ->
                    if (connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED) {
                        IMMICH_TIER_2_CEILING_BYTES
                    } else null
                RemoteServiceId.IOPAINT,
                RemoteServiceId.SNAPOTTER,
                RemoteServiceId.COMFYUI,
                RemoteServiceId.SD_WEBUI_FORGE,
                RemoteServiceId.FASTER_WHISPER ->
                    if (connectionState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                        GPU_TIER_1_CEILING_BYTES
                    } else {
                        GPU_TIER_2_CEILING_BYTES
                    }
                RemoteServiceId.SELF_HOSTED_LLM,
                RemoteServiceId.OPENAI_COMPATIBLE ->
                    if (connectionState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                        BYOK_TIER_1_CEILING_BYTES
                    } else {
                        BYOK_TIER_2_CEILING_BYTES
                    }
                RemoteServiceId.GEMINI_CLOUD -> BYOK_TIER_2_CEILING_BYTES
                RemoteServiceId.GOOGLE_DRIVE,
                RemoteServiceId.DROPBOX,
                RemoteServiceId.ONEDRIVE,
                RemoteServiceId.BOX,
                RemoteServiceId.S3,
                RemoteServiceId.SMB,
                RemoteServiceId.SFTP,
                RemoteServiceId.FTPS,
                RemoteServiceId.WEBDAV,
                RemoteServiceId.NEXTCLOUD,
                RemoteServiceId.NAVIDROME,
                RemoteServiceId.JELLYFIN,
                RemoteServiceId.AUDIOBOOKSHELF,
                RemoteServiceId.GPODDER,
                RemoteServiceId.LISTENBRAINZ,
                RemoteServiceId.PAPERLESS_NGX,
                RemoteServiceId.OPDS -> null
            }
        }

        @Volatile
        var configuredRemoteAiReadTimeoutMs: Long? = null

        fun readTimeoutMs(serviceId: RemoteServiceId, payloadBytes: Long): Long {
            val overrideAiMs = configuredRemoteAiReadTimeoutMs
            if (overrideAiMs != null && serviceId in setOf(
                    RemoteServiceId.IOPAINT,
                    RemoteServiceId.SNAPOTTER,
                    RemoteServiceId.COMFYUI,
                    RemoteServiceId.SD_WEBUI_FORGE,
                    RemoteServiceId.FASTER_WHISPER,
                    RemoteServiceId.SELF_HOSTED_LLM
                )
            ) {
                return if (overrideAiMs <= 0L) 0L else overrideAiMs
            }
            return when (serviceId) {
                RemoteServiceId.IMMICH -> if (payloadBytes >= IMMICH_LARGE_THRESHOLD_BYTES) IMMICH_LARGE_READ_TIMEOUT_MS else 60_000L
                RemoteServiceId.GOOGLE_DRIVE,
                RemoteServiceId.DROPBOX,
                RemoteServiceId.ONEDRIVE,
                RemoteServiceId.BOX,
                RemoteServiceId.S3 -> 120_000L
                RemoteServiceId.IOPAINT,
                RemoteServiceId.SNAPOTTER,
                RemoteServiceId.COMFYUI,
                RemoteServiceId.SD_WEBUI_FORGE,
                RemoteServiceId.FASTER_WHISPER -> 180_000L
                RemoteServiceId.SELF_HOSTED_LLM -> 120_000L
                RemoteServiceId.OPENAI_COMPATIBLE,
                RemoteServiceId.GEMINI_CLOUD -> 90_000L
                RemoteServiceId.SMB,
                RemoteServiceId.SFTP,
                RemoteServiceId.FTPS -> 60_000L
                RemoteServiceId.WEBDAV,
                RemoteServiceId.NEXTCLOUD,
                RemoteServiceId.NAVIDROME -> 120_000L
                RemoteServiceId.JELLYFIN,
                RemoteServiceId.AUDIOBOOKSHELF -> 180_000L
                RemoteServiceId.GPODDER -> 60_000L
                RemoteServiceId.LISTENBRAINZ -> 30_000L
                RemoteServiceId.PAPERLESS_NGX,
                RemoteServiceId.OPDS -> 120_000L
            }
        }

        fun shouldUseResumableChunkedUpload(serviceId: RemoteServiceId, totalBytes: Long): Boolean = when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE -> totalBytes > DRIVE_CHUNK_THRESHOLD_BYTES
            RemoteServiceId.DROPBOX -> totalBytes > DROPBOX_CHUNK_THRESHOLD_BYTES
            RemoteServiceId.ONEDRIVE -> totalBytes > ONEDRIVE_CHUNK_THRESHOLD_BYTES
            RemoteServiceId.BOX -> totalBytes > BOX_CHUNK_THRESHOLD_BYTES
            RemoteServiceId.S3 -> totalBytes > S3_MULTIPART_THRESHOLD_BYTES
            RemoteServiceId.NEXTCLOUD -> totalBytes > NEXTCLOUD_CHUNK_THRESHOLD_BYTES
            else -> false
        }

        fun isResumableSessionValid(
            sessionUri: String?,
            createdAtMs: Long,
            nowMs: Long
        ): Boolean {
            if (sessionUri.isNullOrBlank() || createdAtMs <= 0L) return false
            return (nowMs - createdAtMs) in 0L until DRIVE_SESSION_URI_TTL_MS
        }

        fun clampSmbBufferSize(requestedBytes: Int, negotiatedMaxBytes: Int): Int {
            val safeMax = negotiatedMaxBytes.coerceAtLeast(4096)
            return requestedBytes.coerceIn(4096, safeMax)
        }

        fun smallestFirstComparator(): Comparator<RemoteTransferEntity> =
            compareBy<RemoteTransferEntity>({ it.totalBytes.coerceAtLeast(0L) }, { it.createdAtMs })

        fun computeBackoffDelayMs(
            serviceId: RemoteServiceId,
            attempt: Int,
            httpStatusCode: Int? = null,
            retryAfterSeconds: Long? = null,
            jitterRandom: Double = 0.5
        ): Long {
            if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
                return (retryAfterSeconds * 1_000L).coerceAtMost(300_000L)
            }
            val safeAttempt = attempt.coerceIn(0, 8)
            val baseMs = when {
                httpStatusCode == 403 || httpStatusCode == 429 -> 2_000L
                serviceId == RemoteServiceId.GOOGLE_DRIVE -> 1_500L
                else -> 1_000L
            }
            val expMs = min(120_000.0, baseMs * 2.0.pow(safeAttempt.toDouble()))
            val clampedJitter = jitterRandom.coerceIn(0.0, 1.0)
            // +/- 25% jitter
            val multiplier = 0.75 + (clampedJitter * 0.5)
            return (expMs * multiplier).toLong().coerceAtLeast(500L)
        }

        private fun defaultSlotMap(): Map<RemoteServiceId, ActiveSlotSnapshot> =
            RemoteServiceId.entries.associateWith { id ->
                ActiveSlotSnapshot(id, activeSlots = 0, maxSlots = defaultMaxSlotsFor(id))
            }
    }
}
