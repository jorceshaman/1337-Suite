package com.danielsapps.suite1337.core.ui

import ai.onnxruntime.OrtException
import android.system.ErrnoException
import android.system.OsConstants
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.UnsafeModelFormatException
import com.danielsapps.suite1337.core.ai.enhancer.UnsupportedModelArchitectureException
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiNotConfiguredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPayloadTooLargeException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.backup.BackupDecryptionException
import com.danielsapps.suite1337.core.backup.SuiteBackupFormatException
import com.danielsapps.suite1337.core.documents.kindle.KindleDrmProtectedException
import com.danielsapps.suite1337.core.documents.pdf.PdfPasswordRequiredException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCorruptException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveInsufficientSpaceException
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.archive.ZipSlipSecurityException
import me.zhanghai.android.libarchive.ArchiveException as LibArchiveException
import com.danielsapps.suite1337.core.explorer.privileged.ReadOnlyPartitionException
import com.danielsapps.suite1337.core.media.ZeroByteMediaException
import com.danielsapps.suite1337.core.music.podcasts.GpodderSyncException
import com.danielsapps.suite1337.core.music.podcasts.PodcastFeedParseException
import com.danielsapps.suite1337.core.music.stats.ListenBrainzAuthException
import com.danielsapps.suite1337.core.music.stats.ListenBrainzRateLimitException
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfCacheCapExceededException
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfNotConfiguredException
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUnreachableException
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpException
import com.danielsapps.suite1337.core.remote.documents.OpdsFeedParseException
import com.danielsapps.suite1337.core.remote.documents.OpdsNotConfiguredException
import com.danielsapps.suite1337.core.remote.documents.OpdsUnreachableException
import com.danielsapps.suite1337.core.remote.documents.PaperlessHttpException
import com.danielsapps.suite1337.core.remote.documents.PaperlessNotConfiguredException
import com.danielsapps.suite1337.core.remote.documents.PaperlessUnreachableException
import com.danielsapps.suite1337.core.remote.immich.ImmichDeferredForTier1Exception
import com.danielsapps.suite1337.core.remote.immich.ImmichHttpException
import com.danielsapps.suite1337.core.remote.immich.ImmichNotConfiguredException
import com.danielsapps.suite1337.core.remote.immich.ImmichUnreachableException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinCacheCapExceededException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinHttpException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinNotConfiguredException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinQuickConnectDisabledException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUnreachableException
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthPausedException
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCacheCapExceededException
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeHttpException
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeNotConfiguredException
import com.danielsapps.suite1337.core.remote.network.DiagnosticSubnetRedactor
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionRequiredException
import com.danielsapps.suite1337.core.remote.network.RemoteSocketDiagnosticTag
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudEtagConflictException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudLockedException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudLoginExpiredException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNotConfiguredException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudOcsException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudQuotaExceededException
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import org.apache.commons.net.ftp.FTPConnectionClosedException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.reflect.InvocationTargetException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ExecutionException
import javax.crypto.AEADBadTagException
import javax.net.ssl.SSLException

/**
 * Typed OpenSubsonic protocol error exception so Subsonic Error 40 (wrong username/password) and
 * Error 44 (token/API key login unsupported or rejected) map cleanly without auto-retrying.
 */
class SubsonicApiException(
    val errorCode: Int,
    message: String = "Subsonic error $errorCode"
) : IOException(message)

/**
 * Maps technical exceptions, HTTP errors, storage/SAF denials, ONNX failures, and Subsonic protocol
 * errors into plain-English [UiText] explaining *what happened* and *what to do next*, without
 * exposing raw class names, stack traces, or credentials.
 */
object UserFriendlyErrorMapper {

    private class RemoteDiagnosticStageTag(
        val stage: String
    ) : Throwable(stage, null, false, false)

    private val SMB_CONNECT_STAGES = setOf("resolveEndpoint", "connectShare", "enumerateShares", "connect")

    /** Diagnostic stage previously attached via [attachStageIfAbsent], if any. */
    fun diagnosticStageOf(throwable: Throwable): String? = findDiagnosticStage(collectCauseChain(throwable))

    private val HTTP_STATUS_REGEX = Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE)
    private val PAREN_HTTP_STATUS_REGEX = Regex("""(?:failed|status|code|error)\s*\((\d{3})\)""", RegexOption.IGNORE_CASE)
    private val SUBSONIC_CODE_REGEX = Regex(
        """subsonic.*?\berror(?:\s+code)?[:\s=]+(\d{2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_USERINFO_REGEX = Regex("""[^\s/@:"'<>]+:[^\s/@:"'<>]+@""")

    /**
     * Attaches a stackless stage tag to [throwable] as a suppressed marker without changing
     * the thrown exception type, so remote error cards can show `[stage] RootClass: message`.
     */
    fun attachStageIfAbsent(throwable: Throwable, stage: String): Throwable {
        val cleanStage = stage.trim()
        if (cleanStage.isEmpty()) return throwable
        val existing = findDiagnosticStage(collectCauseChain(throwable))
        if (existing == null) {
            runCatching { throwable.addSuppressed(RemoteDiagnosticStageTag(cleanStage)) }
        }
        return throwable
    }

    /**
     * Formats a single redacted technical diagnostic line for collapsible remote error cards:
     * `[stage] RootThrowableClassName (NtStatus if any): credentialRedactedMessage`.
     */
    fun formatRedactedTechnicalDetails(
        throwable: Throwable,
        defaultStage: String = "open"
    ): String {
        val chain = collectCauseChain(throwable)
        val stage = findDiagnosticStage(chain) ?: defaultStage.trim().ifBlank { "open" }
        val smbApi = chain.firstNotNullOfOrNull { it as? SMBApiException }
        val ntStatusPart = smbApi?.let { api ->
            val statusName = api.status?.name?.takeIf { it.isNotBlank() }
            val hexCode = String.format(Locale.US, "0x%08X", api.statusCode)
            if (statusName != null) " ($statusName / $hexCode)" else " ($hexCode)"
        }.orEmpty()
        val root = chain.lastOrNull() ?: throwable
        val className = root.javaClass.simpleName.ifBlank { root.javaClass.name.substringAfterLast('.') }
        val rawMessage = root.message?.takeIf { it.isNotBlank() }
            ?: chain.asReversed().firstNotNullOfOrNull { it.message?.takeIf(String::isNotBlank) }
            .orEmpty()
        val diagTag = findSocketDiagnosticSnapshot(chain) ?: if (isSocketOrNetworkFailure(chain)) {
            LanAwareNetworkSocketBinder.Default.currentDiagnosticSnapshot(
                tier = 1,
                targetIpv4 = extractFirstIpv4(rawMessage)
            )
        } else {
            null
        }
        val subnetResult = if (diagTag != null) {
            DiagnosticSubnetRedactor.redactIpsAndBuildRoute(
                rawMessage = rawMessage,
                localIpv4 = diagTag.localIpv4,
                localPrefixLen = diagTag.localPrefixLen,
                targetIpv4 = diagTag.targetIpv4 ?: extractFirstIpv4(rawMessage)
            )
        } else {
            null
        }
        val ipRedactedMessage = subnetResult?.redactedMessage ?: rawMessage
        val redacted = com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
            .sanitizeMessage(ipRedactedMessage, maxLen = 280)
            ?.let { BARE_USERINFO_REGEX.replace(it, "[redacted]@") }
            ?.trim()
            .orEmpty()
        val diagSuffix = diagTag?.let { snap ->
            val permStr = if (snap.localNetPermGranted) "granted" else "denied"
            val routePart = subnetResult?.routeSummary?.let { " route=$it" }.orEmpty()
            " [localNetPerm=$permStr tier=${snap.tierLabel} nets=${snap.netsSummary} bound=${snap.boundMode.tag}$routePart]"
        }.orEmpty()
        return if (redacted.isNotEmpty()) {
            "[$stage] $className$ntStatusPart: $redacted$diagSuffix"
        } else {
            "[$stage] $className$ntStatusPart$diagSuffix"
        }
    }

    fun map(throwable: Throwable): UiText {
        val chain = collectCauseChain(throwable)
        val combinedLower = chain
            .mapNotNull { it.message }
            .joinToString(" | ")
            .lowercase(Locale.US)

        // 0. Android 17 (API 37) ACCESS_LOCAL_NETWORK fail-fast gate
        if (chain.any { it is LocalNetworkPermissionRequiredException }) {
            return UiText.StringResource(R.string.error_local_network_permission_required)
        }

        // 1. OpenSubsonic authentication / token errors (Error 40 / 44) & circuit breaker
        chain.firstNotNullOfOrNull { it as? NavidromeAuthPausedException }?.let { paused ->
            return UiText.StringResource(R.string.error_subsonic_auth_paused, paused.errorCode)
        }
        chain.firstNotNullOfOrNull { it as? NavidromeCacheCapExceededException }?.let { cap ->
            return UiText.StringResource(
                R.string.error_navidrome_cache_cap_exceeded,
                cap.usedFormatted,
                cap.capFormatted
            )
        }
        chain.firstNotNullOfOrNull { it as? JellyfinCacheCapExceededException }?.let { cap ->
            return UiText.StringResource(
                R.string.error_jellyfin_cache_cap_exceeded,
                cap.usedFormatted,
                cap.capFormatted
            )
        }
        if (chain.any { it is JellyfinQuickConnectDisabledException }) {
            return UiText.StringResource(R.string.error_jellyfin_quickconnect_disabled)
        }
        if (chain.any { it is JellyfinUnreachableException }) {
            return UiText.StringResource(R.string.error_jellyfin_unreachable)
        }
        chain.firstNotNullOfOrNull { it as? AudiobookshelfCacheCapExceededException }?.let { cap ->
            return UiText.StringResource(
                R.string.error_audiobookshelf_cache_cap_exceeded,
                cap.usedFormatted,
                cap.capFormatted
            )
        }
        if (chain.any { it is AudiobookshelfNotConfiguredException }) {
            return UiText.StringResource(R.string.error_audiobookshelf_not_configured)
        }
        if (chain.any { it is AudiobookshelfUnreachableException }) {
            return UiText.StringResource(R.string.error_audiobookshelf_unreachable)
        }
        if (chain.any { it is PaperlessNotConfiguredException }) {
            return UiText.StringResource(R.string.error_paperless_not_configured)
        }
        if (chain.any { it is PaperlessUnreachableException }) {
            return UiText.StringResource(R.string.error_paperless_unreachable)
        }
        chain.firstNotNullOfOrNull { it as? PaperlessHttpException }?.let { err ->
            return UiText.StringResource(R.string.error_paperless_http, err.statusCode)
        }
        if (chain.any { it is OpdsNotConfiguredException }) {
            return UiText.StringResource(R.string.error_opds_not_configured)
        }
        if (chain.any { it is OpdsUnreachableException }) {
            return UiText.StringResource(R.string.error_opds_unreachable)
        }
        if (chain.any { it is OpdsFeedParseException }) {
            return UiText.StringResource(R.string.error_opds_feed_invalid)
        }
        if (chain.any { it is KindleDrmProtectedException }) {
            return UiText.StringResource(R.string.error_kindle_drm_protected)
        }
        if (chain.any { it is PdfPasswordRequiredException }) {
            return UiText.StringResource(R.string.error_pdf_password_required)
        }
        if (chain.any { it is PodcastFeedParseException }) {
            return UiText.StringResource(R.string.error_podcast_feed_invalid)
        }
        if (chain.any { it is GpodderSyncException }) {
            return UiText.StringResource(R.string.error_gpodder_sync_failed)
        }
        if (chain.any { it is ListenBrainzAuthException }) {
            return UiText.StringResource(R.string.error_listenbrainz_unauthorized)
        }
        chain.firstNotNullOfOrNull { it as? ListenBrainzRateLimitException }?.let { rl ->
            return UiText.StringResource(R.string.error_listenbrainz_rate_limited, rl.resetInSeconds)
        }
        chain.firstNotNullOfOrNull { it as? SubsonicApiException }?.let { subsonic ->
            return mapSubsonicError(subsonic.errorCode)
        }
        SUBSONIC_CODE_REGEX.find(combinedLower)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { code ->
            if (code == 40 || code == 44) return mapSubsonicError(code)
        }

        // 2. Archive password & read-only partition guards
        if (chain.any { it is ArchivePasswordRequiredException }) {
            return UiText.StringResource(R.string.error_archive_password_required)
        }
        if (chain.any {
                it is ReadOnlyPartitionException ||
                    (it is ErrnoException && OsConstants.EROFS != 0 && it.errno == OsConstants.EROFS)
            } ||
            combinedLower.contains("read-only file system") ||
            combinedLower.contains("mounted read-only")
        ) {
            return UiText.StringResource(R.string.error_readonly_partition)
        }

        // 3. SHA-256 / byte-length / ZIP Central Directory integrity mismatches
        if (chain.any { it is com.danielsapps.suite1337.core.remote.transfer.TransferIntegrityException } ||
            combinedLower.contains("sha-256") ||
            combinedLower.contains("sha256") ||
            combinedLower.contains("checksum mismatch") ||
            combinedLower.contains("hash mismatch") ||
            combinedLower.contains("byte size mismatch")
        ) {
            return UiText.StringResource(R.string.error_sha256_mismatch)
        }

        // 4. ENOSPC / low device storage space
        if (chain.any {
                it is ArchiveInsufficientSpaceException ||
                    (it is ErrnoException && OsConstants.ENOSPC != 0 && it.errno == OsConstants.ENOSPC)
            } ||
            combinedLower.contains("enospc") ||
            combinedLower.contains("no space left") ||
            combinedLower.contains("disk full") ||
            combinedLower.contains("not enough space") ||
            combinedLower.contains("insufficient space")
        ) {
            return UiText.StringResource(R.string.error_storage_full)
        }

        // 5. Remote configuration, Wi-Fi/local-Wi-Fi deferral, background time & quota limits
        if (chain.any { it is ImmichDeferredForTier1Exception } ||
            combinedLower.contains("deferred until tier 1") ||
            combinedLower.contains("waiting for local wi-fi") ||
            combinedLower.contains("exceeds remote web address limit")
        ) {
            return UiText.StringResource(R.string.error_remote_waiting_local_wifi)
        }
        if (combinedLower.contains("waiting for unmetered wi-fi") ||
            combinedLower.contains("unmetered wi-fi required") ||
            combinedLower.contains("waiting for wi-fi")
        ) {
            return UiText.StringResource(R.string.error_remote_waiting_wifi)
        }
        if ((combinedLower.contains("6-hour") || combinedLower.contains("6h") || combinedLower.contains("fgs")) &&
            (combinedLower.contains("budget") ||
                combinedLower.contains("limit") ||
                combinedLower.contains("quota") ||
                combinedLower.contains("background") ||
                combinedLower.contains("runtime"))
        ) {
            return UiText.StringResource(R.string.error_bg_sync_time_exhausted)
        }
        if (chain.any {
                it is ImmichNotConfiguredException ||
                    it is RemoteAiNotConfiguredException ||
                    it is NavidromeNotConfiguredException ||
                    it is NextcloudNotConfiguredException ||
                    it is JellyfinNotConfiguredException
            } ||
            combinedLower.contains("credentials are missing") ||
            combinedLower.contains("is not configured")
        ) {
            return UiText.StringResource(R.string.error_remote_not_configured)
        }
        if (chain.any { it is NextcloudEtagConflictException }) {
            return UiText.StringResource(R.string.error_nextcloud_etag_conflict)
        }
        if (chain.any { it is NextcloudLockedException }) {
            return UiText.StringResource(R.string.error_nextcloud_file_locked)
        }
        if (chain.any { it is NextcloudLoginExpiredException }) {
            return UiText.StringResource(R.string.error_nextcloud_login_expired)
        }
        if (chain.any { it is NextcloudQuotaExceededException }) {
            return UiText.StringResource(R.string.error_nextcloud_quota_exceeded)
        }
        if (combinedLower.contains("730 gb") ||
            combinedLower.contains("quota exceeded") ||
            combinedLower.contains("storage quota") ||
            combinedLower.contains("insufficient storage")
        ) {
            return UiText.StringResource(R.string.error_remote_quota_exceeded)
        }

        // 6. ONNX Runtime / OOM / missing model failures
        val isOutOfMemory = chain.any { it is OutOfMemoryError } ||
            combinedLower.contains("out of memory") ||
            combinedLower.contains("cannot allocate memory") ||
            combinedLower.contains("std::bad_alloc") ||
            combinedLower.contains("bad_alloc")
        if (isOutOfMemory) {
            return UiText.StringResource(R.string.error_onnx_or_device_oom)
        }
        if (chain.any { it is ModelRequiredException }) {
            return UiText.StringResource(R.string.error_onnx_model_required)
        }
        if (chain.any {
                it is OrtException ||
                    it is UnsafeModelFormatException ||
                    it is UnsupportedModelArchitectureException
            } ||
            combinedLower.contains("ortenvironment") ||
            combinedLower.contains("ortsession") ||
            combinedLower.contains("onnx") && (
                combinedLower.contains("init") ||
                    combinedLower.contains("load") ||
                    combinedLower.contains("invalid") ||
                    combinedLower.contains("corrupt") ||
                    combinedLower.contains("protobuf")
                )
        ) {
            return UiText.StringResource(R.string.error_onnx_init_failed)
        }

        // 7. Archive path traversal safety block & corrupt/unsupported archive headers
        if (chain.any { it is ZipSlipSecurityException }) {
            return UiText.StringResource(R.string.error_archive_unsafe_path)
        }
        if (chain.any { it is ArchiveCorruptException || it is LibArchiveException } ||
            combinedLower.contains("bad rar file") ||
            combinedLower.contains("invalid rar file") ||
            combinedLower.contains("corrupted rar")
        ) {
            return UiText.StringResource(R.string.error_archive_corrupt)
        }

        // 8. Encrypted .1337backup failures
        if (chain.any { it is BackupDecryptionException || it is AEADBadTagException }) {
            return UiText.StringResource(R.string.error_backup_wrong_passphrase)
        }
        chain.firstNotNullOfOrNull { it as? SuiteBackupFormatException }?.let { fmt ->
            return when (fmt.kind) {
                SuiteBackupFormatException.Kind.INVALID_ARCHIVE ->
                    UiText.StringResource(R.string.error_backup_invalid_archive)
                SuiteBackupFormatException.Kind.UNSUPPORTED_VERSION ->
                    UiText.StringResource(R.string.error_backup_unsupported_version, fmt.numericArg)
                SuiteBackupFormatException.Kind.TOO_LARGE ->
                    UiText.StringResource(R.string.error_backup_too_large)
            }
        }

        // 9. SMB / SFTP / FTPS / OAuth protocol errors (checked before local SAF permission matching)
        chain.firstNotNullOfOrNull { it as? SMBApiException }?.let { smb ->
            return mapSmbApiException(smb)
        }
        if (chain.any { it is com.hierynomus.security.SecurityException }) {
            return UiText.StringResource(R.string.error_smb_security_negotiation)
        }
        if (chain.any { it is LinkageError } && (
                chain.any {
                    it is SMBRuntimeException ||
                        it is SMBApiException ||
                        it.javaClass.name.contains("hierynomus", ignoreCase = true) ||
                        it.javaClass.name.contains("bouncycastle", ignoreCase = true) ||
                        it.stackTrace.firstOrNull()?.className?.let { cls ->
                            cls.contains("hierynomus", ignoreCase = true) ||
                                cls.contains("bouncycastle", ignoreCase = true) ||
                                cls.contains(".smb.", ignoreCase = true)
                        } == true
                } ||
                    combinedLower.contains("bouncycastle") ||
                    combinedLower.contains("aes") ||
                    combinedLower.contains("smb")
                )
        ) {
            return UiText.StringResource(R.string.error_smb_security_negotiation)
        }
        if (combinedLower.contains("not enough credits") ||
            combinedLower.contains("smb credit") ||
            combinedLower.contains("status_insuff_server_resources")
        ) {
            return UiText.StringResource(R.string.error_smb_server_busy)
        }
        chain.firstNotNullOfOrNull { it as? SFTPException }?.let { sftp ->
            when (sftp.statusCode) {
                Response.StatusCode.NO_SUCH_FILE,
                Response.StatusCode.NO_SUCH_PATH -> return UiText.StringResource(R.string.error_http_404)
                Response.StatusCode.PERMISSION_DENIED -> return UiText.StringResource(R.string.error_http_403)
                else -> Unit
            }
        }
        if (combinedLower.contains("fingerprint mismatch") ||
            (combinedLower.contains("host key") && combinedLower.contains("mismatch"))
        ) {
            return UiText.StringResource(R.string.error_sftp_host_key_mismatch)
        }
        if (combinedLower.contains("oauth") && (
                combinedLower.contains("expired") ||
                    combinedLower.contains("invalid_grant") ||
                    combinedLower.contains("invalid_client") ||
                    combinedLower.contains("redirect rejected")
                )
        ) {
            return UiText.StringResource(R.string.error_oauth_reauth_required)
        }
        if (combinedLower.contains("ftps authentication failed") ||
            (combinedLower.contains("530") && combinedLower.contains("ftps"))
        ) {
            return UiText.StringResource(R.string.error_http_401)
        }

        // 10. SAF / storage permission denials
        if (chain.any { it is SecurityException } ||
            (chain.any {
                it is ErrnoException && (
                    (OsConstants.EACCES != 0 && it.errno == OsConstants.EACCES) ||
                        (OsConstants.EPERM != 0 && it.errno == OsConstants.EPERM)
                    )
            }) ||
            combinedLower.contains("permission denied") ||
            combinedLower.contains("eacces") ||
            combinedLower.contains("eperm") ||
            combinedLower.contains("persistable uri") ||
            combinedLower.contains("requires manage_external_storage")
        ) {
            return UiText.StringResource(R.string.error_saf_permission_denied)
        }

        // 11. Typed & parsed HTTP status failures
        extractHttpStatus(chain, combinedLower)?.let { statusCode ->
            return mapHttpStatus(statusCode)
        }

        // 12. Network transport & SSH/SMB/FTP connection failures.
        // `Server unreachable on Wi-Fi right now` is reserved for genuine connect/route failures
        // (ConnectException, NoRouteToHostException, connect-phase SocketTimeoutException) inside an
        // SMB context; mid-transfer read timeouts, DNS failures and SMB protocol errors map to
        // their own distinct messages.
        val smbProtocolError = chain.any {
            it is SMBRuntimeException || it is com.hierynomus.protocol.transport.TransportException
        }
        val smbContext = smbProtocolError || findDiagnosticStage(chain) in SMB_CONNECT_STAGES
        val connectPhaseTimeout = chain.any { it is SocketTimeoutException } &&
            (combinedLower.contains("connect timed out") ||
                combinedLower.contains("failed to connect") ||
                findDiagnosticStage(chain) in SMB_CONNECT_STAGES)
        if (smbContext && (
                connectPhaseTimeout ||
                    chain.any { it is ConnectException || it is NoRouteToHostException }
                ) && chain.none { it is UnknownHostException }
        ) {
            return UiText.StringResource(R.string.error_smb_unreachable_wifi)
        }
        if (chain.any { it is SocketTimeoutException } ||
            (chain.any { it is InterruptedIOException } &&
                (combinedLower.contains("timeout") || combinedLower.contains("timed out")))
        ) {
            return UiText.StringResource(R.string.error_network_timeout)
        }
        if (chain.any { it is UnknownHostException }) {
            return UiText.StringResource(R.string.error_network_unknown_host)
        }
        chain.firstNotNullOfOrNull { it as? SSHException }?.let { ssh ->
            return mapSshException(ssh)
        }
        if (chain.any { it is SSLException || it is CertificateException }) {
            return UiText.StringResource(R.string.error_network_tls)
        }
        if (smbProtocolError) {
            // Dropped session / reset / protocol failure after a successful connect: retryable, but
            // not an unreachable server.
            return if (combinedLower.contains("timeout") || combinedLower.contains("timed out")) {
                UiText.StringResource(R.string.error_network_timeout)
            } else {
                UiText.StringResource(R.string.error_smb_server_busy)
            }
        }
        if (chain.any {
                it is ConnectException ||
                    it is NoRouteToHostException ||
                    it is ImmichUnreachableException ||
                    it is RemoteAiUnreachableException ||
                    it is FTPConnectionClosedException
            }
        ) {
            return UiText.StringResource(R.string.error_network_connect)
        }

        // 13. Empty / missing files
        if (chain.any { it is ZeroByteMediaException }) {
            return UiText.StringResource(R.string.error_file_empty)
        }
        if (chain.any { it is FileNotFoundException }) {
            return UiText.StringResource(R.string.error_file_not_found)
        }

        return UiText.StringResource(R.string.error_unexpected_fallback)
    }

    fun mapHttpStatus(statusCode: Int): UiText = when (statusCode) {
        401 -> UiText.StringResource(R.string.error_http_401)
        403 -> UiText.StringResource(R.string.error_http_403)
        404 -> UiText.StringResource(R.string.error_http_404)
        412 -> UiText.StringResource(R.string.error_nextcloud_etag_conflict)
        413 -> UiText.StringResource(R.string.error_http_413)
        423 -> UiText.StringResource(R.string.error_nextcloud_file_locked)
        429 -> UiText.StringResource(R.string.error_http_429)
        507 -> UiText.StringResource(R.string.error_remote_quota_exceeded)
        in 500..599 -> UiText.StringResource(R.string.error_http_5xx)
        in 400..499 -> UiText.StringResource(R.string.error_http_4xx_generic)
        else -> UiText.StringResource(R.string.error_unexpected_fallback)
    }

    fun mapSubsonicError(errorCode: Int): UiText = when (errorCode) {
        40 -> UiText.StringResource(R.string.error_subsonic_wrong_credentials)
        41 -> UiText.StringResource(R.string.error_subsonic_ldap_token_41)
        42, 43 -> UiText.StringResource(R.string.error_subsonic_mixed_auth_43)
        44 -> UiText.StringResource(R.string.error_subsonic_token_not_supported)
        50 -> UiText.StringResource(R.string.error_subsonic_readonly_playlist_50)
        70 -> UiText.StringResource(R.string.error_subsonic_not_found_70)
        else -> UiText.StringResource(R.string.error_subsonic_generic, errorCode)
    }

    private fun mapSmbApiException(smb: SMBApiException): UiText {
        val status = smb.status
        val code = smb.statusCode
        val msgLower = smb.message?.lowercase(Locale.US).orEmpty()
        return when {
            status == NtStatus.STATUS_LOGON_FAILURE ||
                status == NtStatus.STATUS_ACCOUNT_DISABLED ||
                status == NtStatus.STATUS_PASSWORD_EXPIRED ||
                status == NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED ||
                code == 0xC000006DL || /* STATUS_LOGON_FAILURE */
                code == 0xC000006AL || /* STATUS_WRONG_PASSWORD */
                code == 0xC0000064L || /* STATUS_NO_SUCH_USER */
                code == 0xC000006EL || /* STATUS_ACCOUNT_RESTRICTION */
                code == 0xC0000071L || /* STATUS_PASSWORD_EXPIRED */
                code == 0xC0000072L || /* STATUS_ACCOUNT_DISABLED */
                code == 0xC000015BL || /* STATUS_LOGON_TYPE_NOT_GRANTED */
                code == 0xC0000234L -> /* STATUS_ACCOUNT_LOCKED_OUT */
                UiText.StringResource(R.string.error_smb_wrong_credentials)

            status == NtStatus.STATUS_ACCESS_DENIED ||
                status == NtStatus.STATUS_PRIVILEGE_NOT_HELD ||
                status == NtStatus.STATUS_CANNOT_DELETE ||
                status == NtStatus.STATUS_SHARING_VIOLATION ||
                code == 0xC0000022L || /* STATUS_ACCESS_DENIED */
                code == 0xC00000CAL || /* STATUS_NETWORK_ACCESS_DENIED */
                code == 0xC00000A2L || /* STATUS_MEDIA_WRITE_PROTECTED */
                code == 0xC0000043L -> /* STATUS_SHARING_VIOLATION */
                UiText.StringResource(R.string.error_smb_permission_denied)

            status == NtStatus.STATUS_BAD_NETWORK_NAME ||
                status == NtStatus.STATUS_BAD_NETWORK_PATH ||
                code == 0xC00000CCL || /* STATUS_BAD_NETWORK_NAME */
                code == 0xC00000BEL -> /* STATUS_BAD_NETWORK_PATH */
                UiText.StringResource(R.string.error_smb_share_not_found)

            status == NtStatus.STATUS_OBJECT_NAME_INVALID ||
                status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ||
                status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ||
                status == NtStatus.STATUS_NOT_FOUND ||
                status == NtStatus.STATUS_NO_SUCH_FILE ||
                status == NtStatus.STATUS_NOT_A_DIRECTORY ||
                code == 0xC0000033L || /* STATUS_OBJECT_NAME_INVALID */
                code == 0xC0000034L || /* STATUS_OBJECT_NAME_NOT_FOUND */
                code == 0xC000003AL || /* STATUS_OBJECT_PATH_NOT_FOUND */
                code == 0xC000003BL || /* STATUS_OBJECT_PATH_SYNTAX_BAD */
                code == 0xC0000103L -> /* STATUS_NOT_A_DIRECTORY */
                UiText.StringResource(R.string.error_smb_path_not_found)

            status == NtStatus.STATUS_DISK_FULL ->
                UiText.StringResource(R.string.error_remote_quota_exceeded)

            status == NtStatus.STATUS_INSUFF_SERVER_RESOURCES ||
                status == NtStatus.STATUS_INSUFFICIENT_RESOURCES ||
                status == NtStatus.STATUS_RETRY ||
                msgLower.contains("credit") ->
                UiText.StringResource(R.string.error_smb_server_busy)

            status == NtStatus.STATUS_NETWORK_NAME_DELETED ||
                status == NtStatus.STATUS_USER_SESSION_DELETED ||
                status == NtStatus.STATUS_CONNECTION_DISCONNECTED ||
                status == NtStatus.STATUS_FILE_CLOSED ||
                status == NtStatus.STATUS_NETWORK_SESSION_EXPIRED ->
                UiText.StringResource(R.string.error_smb_server_busy)

            else -> UiText.StringResource(R.string.error_unexpected_fallback)
        }
    }

    private fun mapSshException(ssh: SSHException): UiText {
        val msgLower = ssh.message?.lowercase(Locale.US).orEmpty()
        return when {
            ssh is UserAuthException ||
                msgLower.contains("auth fail") ||
                msgLower.contains("auth cancel") ||
                msgLower.contains("exhausted available authentication") ->
                UiText.StringResource(R.string.error_http_401)

            msgLower.contains("hostkey") ||
                msgLower.contains("host key") ||
                msgLower.contains("not verifiable") ||
                msgLower.contains("fingerprint") ->
                UiText.StringResource(R.string.error_sftp_host_key_mismatch)

            ssh is TransportException && (msgLower.contains("timeout") || msgLower.contains("timed out")) ->
                UiText.StringResource(R.string.error_network_timeout)

            msgLower.contains("timeout") ||
                msgLower.contains("timed out") ->
                UiText.StringResource(R.string.error_network_timeout)

            msgLower.contains("unknownhost") ||
                msgLower.contains("unknown host") ->
                UiText.StringResource(R.string.error_network_unknown_host)

            else -> UiText.StringResource(R.string.error_network_connect)
        }
    }

    private fun extractHttpStatus(chain: List<Throwable>, combinedLower: String): Int? {
        for (item in chain) {
            when (item) {
                is ImmichHttpException -> return item.statusCode
                is JellyfinHttpException -> return item.statusCode
                is NavidromeHttpException -> return item.statusCode
                is NextcloudOcsException -> return item.httpStatusCode
                is CloudHttpException -> return item.statusCode
                is RemoteAiHttpException -> return item.statusCode
                is RemoteAiPayloadTooLargeException -> return 413
                is RemoteAiQuotaExceededException -> return 429
            }
        }
        return HTTP_STATUS_REGEX.find(combinedLower)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: PAREN_HTTP_STATUS_REGEX.find(combinedLower)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun findDiagnosticStage(chain: List<Throwable>): String? {
        for (item in chain) {
            for (sup in item.suppressed) {
                if (sup is RemoteDiagnosticStageTag && sup.stage.isNotBlank()) {
                    return sup.stage
                }
            }
        }
        return null
    }

    private fun findSocketDiagnosticSnapshot(
        chain: List<Throwable>
    ): com.danielsapps.suite1337.core.remote.network.RemoteSocketDiagnosticSnapshot? {
        for (item in chain) {
            for (sup in item.suppressed) {
                if (sup is RemoteSocketDiagnosticTag) {
                    return sup.snapshot
                }
            }
        }
        return null
    }

    private fun isSocketOrNetworkFailure(chain: List<Throwable>): Boolean = chain.any {
        it is LocalNetworkPermissionRequiredException ||
            it is SocketTimeoutException ||
            it is ConnectException ||
            it is NoRouteToHostException ||
            it is java.net.SocketException ||
            it is UnknownHostException ||
            it is SSLException ||
            it is com.hierynomus.protocol.transport.TransportException ||
            it is SMBRuntimeException ||
            it is SSHException ||
            it is FTPConnectionClosedException
    }

    private val FIRST_IPV4_REGEX = Regex(
        """\b((?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?))\b"""
    )

    private fun extractFirstIpv4(raw: String): String? =
        FIRST_IPV4_REGEX.find(raw)?.groupValues?.getOrNull(1)

    private fun collectCauseChain(root: Throwable): List<Throwable> {
        val result = ArrayList<Throwable>(6)
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = root
        while (current != null && result.size < 16 && seen.add(current)) {
            result += current
            current = when (current) {
                is InvocationTargetException -> current.targetException ?: current.cause
                is ExecutionException -> current.cause
                is ExceptionInInitializerError -> current.exception ?: current.cause
                else -> current.cause
            }
        }
        return result
    }
}
