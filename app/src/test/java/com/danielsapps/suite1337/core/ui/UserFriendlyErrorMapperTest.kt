package com.danielsapps.suite1337.core.ui

import ai.onnxruntime.OrtException
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.UnsafeModelFormatException
import com.danielsapps.suite1337.core.ai.enhancer.UnsupportedModelArchitectureException
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPayloadTooLargeException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.backup.BackupDecryptionException
import com.danielsapps.suite1337.core.backup.SuiteBackupFormatException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveInsufficientSpaceException
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.archive.ZipSlipSecurityException
import com.danielsapps.suite1337.core.explorer.privileged.ReadOnlyPartitionException
import com.danielsapps.suite1337.core.media.ZeroByteMediaException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpException
import com.danielsapps.suite1337.core.remote.immich.ImmichDeferredForTier1Exception
import com.danielsapps.suite1337.core.remote.immich.ImmichHttpException
import com.danielsapps.suite1337.core.remote.immich.ImmichNotConfiguredException
import com.danielsapps.suite1337.core.remote.immich.ImmichUnreachableException
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.crypto.AEADBadTagException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserFriendlyErrorMapperTest {

    private val context = XmlResourcesTestContext.create()

    @Test
    fun networkFailures_mapToPlainEnglishWithActionableNextSteps() {
        assertMapped(
            R.string.error_network_timeout,
            SocketTimeoutException("Read timed out"),
            InterruptedIOException("Socket timeout waiting for response")
        )
        assertMapped(
            R.string.error_network_connect,
            ConnectException("Failed to connect to /192.168.1.50:2283"),
            ImmichUnreachableException("Immich unreachable"),
            RemoteAiUnreachableException(RemoteServiceId.IOPAINT, "IOPaint offline")
        )
        assertMapped(
            R.string.error_network_unknown_host,
            UnknownHostException("Unable to resolve host \"nas.local\": No address associated with hostname")
        )
        assertMapped(
            R.string.error_network_tls,
            SSLException("SSL handshake aborted"),
            CertificateException("Certificate pinning failure")
        )
    }

    @Test
    fun httpStatusFailures_mapTypedAndParsedCodes() {
        assertMapped(R.string.error_http_401, ImmichHttpException(401, "HTTP 401"))
        assertMapped(R.string.error_http_403, CloudHttpException(403, "HTTP 403"))
        assertMapped(
            R.string.error_http_404,
            RemoteAiHttpException(RemoteServiceId.IOPAINT, 404, "HTTP 404")
        )
        assertMapped(
            R.string.error_http_413,
            RemoteAiPayloadTooLargeException(
                serviceId = RemoteServiceId.IOPAINT,
                payloadBytes = 100L,
                ceilingBytes = 50L,
                deferredForTier1 = false,
                message = "too large"
            )
        )
        assertMapped(
            R.string.error_http_429,
            RemoteAiQuotaExceededException(RemoteServiceId.OPENAI_COMPATIBLE, "quota")
        )
        assertMapped(R.string.error_http_5xx, CloudHttpException(503, "HTTP 503"))
        assertMapped(R.string.error_http_5xx, IOException("Server returned HTTP 500 Internal Server Error"))

        assertEquals(UiText.StringResource(R.string.error_http_401), UserFriendlyErrorMapper.mapHttpStatus(401))
        assertEquals(UiText.StringResource(R.string.error_http_403), UserFriendlyErrorMapper.mapHttpStatus(403))
        assertEquals(UiText.StringResource(R.string.error_http_404), UserFriendlyErrorMapper.mapHttpStatus(404))
        assertEquals(UiText.StringResource(R.string.error_http_413), UserFriendlyErrorMapper.mapHttpStatus(413))
        assertEquals(UiText.StringResource(R.string.error_http_429), UserFriendlyErrorMapper.mapHttpStatus(429))
        assertEquals(UiText.StringResource(R.string.error_http_5xx), UserFriendlyErrorMapper.mapHttpStatus(500))
        assertEquals(UiText.StringResource(R.string.error_http_5xx), UserFriendlyErrorMapper.mapHttpStatus(502))
        assertEquals(UiText.StringResource(R.string.error_http_4xx_generic), UserFriendlyErrorMapper.mapHttpStatus(418))
    }

    @Test
    fun storageIntegrityAndSafErrors_mapWithoutRawErrnoOrTechnicalJargon() {
        assertMapped(
            R.string.error_storage_full,
            ArchiveInsufficientSpaceException(1000L, 100L, "Not enough space"),
            IOException("write failed: ENOSPC (No space left on device)")
        )
        assertMapped(
            R.string.error_sha256_mismatch,
            IOException("SHA-256 mismatch for model.onnx"),
            IOException("Checksum mismatch during transfer")
        )
        assertMapped(
            R.string.error_saf_permission_denied,
            SecurityException("Permission denial: opening provider requires persistable URI permission"),
            IOException("open failed: EACCES (Permission denied)")
        )
    }

    @Test
    fun onnxAndAiErrors_mapOomMissingModelAndInitFailures() {
        assertMapped(
            R.string.error_onnx_or_device_oom,
            OutOfMemoryError("Java heap space"),
            IOException("Native std::bad_alloc during inference")
        )
        assertMapped(
            R.string.error_onnx_init_failed,
            OrtException("Invalid protobuf"),
            UnsafeModelFormatException("pickle detected"),
            UnsupportedModelArchitectureException("unknown arch")
        )
        assertMapped(
            R.string.error_onnx_model_required,
            ModelRequiredException(LocalAiCapability.BACKGROUND_REMOVAL)
        )
    }

    @Test
    fun subsonicErrors40And44_mapBothTypedAndMessageForms() {
        assertMapped(
            R.string.error_subsonic_wrong_credentials,
            SubsonicApiException(40),
            IOException("Subsonic API error 40: Wrong username or password")
        )
        assertMapped(
            R.string.error_subsonic_token_not_supported,
            SubsonicApiException(44),
            IOException("Subsonic error code: 44")
        )
        assertEquals(
            UiText.StringResource(R.string.error_subsonic_wrong_credentials),
            UserFriendlyErrorMapper.mapSubsonicError(40)
        )
        assertEquals(
            UiText.StringResource(R.string.error_subsonic_token_not_supported),
            UserFriendlyErrorMapper.mapSubsonicError(44)
        )
        assertEquals(
            UiText.StringResource(R.string.error_subsonic_generic, 99),
            UserFriendlyErrorMapper.mapSubsonicError(99)
        )
    }

    @Test
    fun backupAndArchiveErrors_mapCleanlyIncludingVersionArgument() {
        assertMapped(
            R.string.error_backup_wrong_passphrase,
            BackupDecryptionException("GCM tag mismatch"),
            AEADBadTagException("Tag mismatch")
        )
        assertMapped(
            R.string.error_backup_invalid_archive,
            SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "bad magic"
            )
        )
        assertMapped(
            R.string.error_backup_too_large,
            SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.TOO_LARGE,
                message = "too big"
            )
        )
        assertMapped(
            R.string.error_archive_unsafe_path,
            ZipSlipSecurityException("../evil")
        )

        val unsupportedVersionUi = UserFriendlyErrorMapper.map(
            SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.UNSUPPORTED_VERSION,
                numericArg = 99,
                message = "v99"
            )
        )
        assertEquals(UiText.StringResource(R.string.error_backup_unsupported_version, 99), unsupportedVersionUi)
        val unsupportedText = unsupportedVersionUi.asString(context)
        assertFriendlyCopy(unsupportedText)
        assertTrue(unsupportedText.contains("99"))
    }

    @Test
    fun fileErrorsNestedCausesFallbackAndZeroSecretLeaks_areEnforced() {
        assertMapped(R.string.error_file_empty, ZeroByteMediaException("clip.mp4"))
        assertMapped(R.string.error_file_not_found, FileNotFoundException("/storage/emulated/0/missing.mp4"))
        assertMapped(
            R.string.error_network_timeout,
            RuntimeException("Wrapper", SocketTimeoutException("timed out"))
        )
        assertMapped(
            R.string.error_unexpected_fallback,
            IllegalStateException("Internal state invariant")
        )

        val sensitiveMessage = UserFriendlyErrorMapper.map(
            ConnectException("Failed to connect to https://secret-token@nas.example.com:8443/api?apiKey=SUPERSECRET123")
        ).asString(context)
        assertFriendlyCopy(sensitiveMessage)
        assertFalse(sensitiveMessage.contains("secret-token"))
        assertFalse(sensitiveMessage.contains("SUPERSECRET123"))
        assertFalse(sensitiveMessage.contains("nas.example.com"))
        assertFalse(sensitiveMessage.contains("8443"))
    }

    @Test
    fun remoteProtocolsArchiveAndQuotaErrors_mapToPlainEnglish() {
        assertMapped(
            R.string.error_archive_password_required,
            ArchivePasswordRequiredException("Incorrect password", wrongPassword = true)
        )
        assertMapped(
            R.string.error_readonly_partition,
            ReadOnlyPartitionException("/system is read-only")
        )
        assertMapped(
            R.string.error_remote_not_configured,
            ImmichNotConfiguredException("Immich URL not set")
        )
        assertMapped(
            R.string.error_remote_waiting_local_wifi,
            ImmichDeferredForTier1Exception("Deferred >95 MB"),
            IOException("Deferred until Tier 1 local IP connects"),
            IOException("Waiting for local Wi-Fi"),
            IOException("Upload exceeds Remote Web Address limit")
        )
        assertMapped(
            R.string.error_remote_waiting_wifi,
            IOException("Waiting for Wi-Fi connection"),
            IOException("Waiting for unmetered Wi-Fi"),
            IOException("Unmetered Wi-Fi required for large sync")
        )
        assertMapped(
            R.string.error_bg_sync_time_exhausted,
            IOException("Android 6-hour background runtime limit reached"),
            IOException("FGS 6h quota exhausted")
        )
        assertMapped(
            R.string.error_smb_wrong_credentials,
            SMBApiException(
                NtStatus.STATUS_LOGON_FAILURE.value,
                SMB2MessageCommandCode.SMB2_SESSION_SETUP,
                null
            )
        )
        assertMapped(
            R.string.error_http_401,
            UserAuthException("Auth fail"),
            IOException("FTPS authentication failed: 530 Login incorrect")
        )
        assertMapped(
            R.string.error_smb_permission_denied,
            SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2MessageCommandCode.SMB2_CREATE,
                null
            )
        )
        assertMapped(
            R.string.error_http_403,
            SFTPException(Response.StatusCode.PERMISSION_DENIED, "Permission denied")
        )
        assertMapped(
            R.string.error_smb_path_not_found,
            SMBApiException(
                NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value,
                SMB2MessageCommandCode.SMB2_CREATE,
                null
            ),
            SMBApiException(
                NtStatus.STATUS_OBJECT_NAME_INVALID.value,
                SMB2MessageCommandCode.SMB2_CREATE,
                null
            )
        )
        assertMapped(
            R.string.error_smb_share_not_found,
            SMBApiException(
                NtStatus.STATUS_BAD_NETWORK_NAME.value,
                SMB2MessageCommandCode.SMB2_TREE_CONNECT,
                null
            )
        )
        assertMapped(
            R.string.error_http_404,
            SFTPException(Response.StatusCode.NO_SUCH_FILE, "No such file")
        )
        assertMapped(
            R.string.error_smb_server_busy,
            SMBApiException(
                NtStatus.STATUS_INSUFF_SERVER_RESOURCES.value,
                SMB2MessageCommandCode.SMB2_READ,
                null
            ),
            IOException("Not enough credits on SMB channel")
        )
        assertMapped(
            R.string.error_sftp_host_key_mismatch,
            SSHException("HostKey has been changed")
        )
        assertMapped(
            R.string.error_remote_quota_exceeded,
            IOException("Google Drive 730 GB rolling 24h cap reached"),
            IOException("WebDAV MOVE failed (507)")
        )
        assertMapped(
            R.string.error_oauth_reauth_required,
            IOException("OAuth token expired: invalid_grant")
        )
    }

    private fun assertMapped(expectedResId: Int, vararg throwables: Throwable) {
        for (throwable in throwables) {
            val mapped = UserFriendlyErrorMapper.map(throwable)
            assertEquals(
                "Unexpected resource ID for ${throwable::class.java.simpleName}: ${throwable.message}",
                UiText.StringResource(expectedResId),
                mapped
            )
            val text = mapped.asString(context)
            assertFriendlyCopy(text)
        }
    }

    private fun assertFriendlyCopy(text: String) {
        assertTrue("Resolved message must not be blank", text.isNotBlank())
        val sentences = text.split('.').map { it.trim() }.filter { it.isNotEmpty() }
        assertTrue(
            "Expected what-happened + what-to-do-next sentences, got: $text",
            sentences.size >= 2
        )
        val forbiddenTokens = listOf(
            "Exception",
            "Error",
            "java.",
            "kotlin.",
            "ai.onnxruntime",
            "ENOSPC",
            "EACCES",
            "at com."
        )
        for (token in forbiddenTokens) {
            assertFalse("Forbidden technical token '$token' leaked in: $text", text.contains(token))
        }
    }
}
