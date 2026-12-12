package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import java.lang.reflect.InvocationTargetException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

data class SmbEndpointSpec(
    val host: String,
    val port: Int,
    val shareName: String,
    val rootSubPath: String
) {
    /** True when configured against a server root (`smb://host/`) without a fixed share name. */
    val isWholeServerRoot: Boolean
        get() = shareName.isBlank()

    /**
     * Converts a Mount-relative virtual path (`/movies/clip.mkv`) into an SMB share-relative
     * backslash path (`subroot\movies\clip.mkv`).
     */
    fun toShareRelativePath(virtualPath: String): String {
        val resolved = SmbUriAndHostResolver.resolveShareTarget(this, virtualPath)
        return resolved.diskShareRelativePath
    }

    /**
     * Converts an SMB share-relative path back to a mount-relative POSIX path (`/movies/clip.mkv`).
     */
    fun toMountVirtualPath(shareRelativePath: String): String {
        val clean = shareRelativePath.replace('\\', '/').trim('/')
        val sub = rootSubPath.replace('\\', '/').trim('/')
        val stripped = when {
            sub.isBlank() -> clean
            clean == sub -> ""
            clean.startsWith("$sub/") -> clean.removePrefix("$sub/")
            else -> clean
        }
        return if (stripped.isBlank()) "/" else "/$stripped"
    }

    companion object {
        const val DEFAULT_SMB_PORT = 445

        fun parse(endpointUrl: String, config: RemoteServiceConfig): SmbEndpointSpec {
            val raw = SmbUriAndHostResolver.stripNullsAndPercentZero(endpointUrl)
            val normalizedUri = if (raw.contains("://")) raw else "smb://$raw"
            val parsed = SmbUriAndHostResolver.parseLooseSmbUrl(normalizedUri)
                ?: throw IllegalArgumentException("Missing host in SMB endpoint URL.")
            val scheme = parsed.scheme.lowercase(Locale.US)
            require(scheme == "smb" || scheme == "cifs") {
                "Invalid SMB endpoint scheme '$scheme'"
            }
            val host = SmbUriAndHostResolver.extractCleanHost(parsed.host)
                .takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Missing host in SMB endpoint URL.")
            val port = parsed.port?.takeIf { it in 1..65535 } ?: DEFAULT_SMB_PORT

            val urlSegments = parsed.decodedSegments
                .map { SmbUriAndHostResolver.sanitizeNdrString(it) }
                .filter { it.isNotBlank() }
            val domainOrShareRaw = SmbUriAndHostResolver.sanitizeNdrString(config.domainOrShare)
            val rootConfigSegments = SmbUriAndHostResolver.sanitizePersistedPath(config.remoteRootPath)
                .split('/')
                .map { SmbUriAndHostResolver.decodeSingleUriSegment(it).trim() }
                .filter { it.isNotBlank() }

            val shareName: String
            val subPathSegments: List<String>

            if (urlSegments.isNotEmpty()) {
                shareName = urlSegments.first()
                val urlSub = urlSegments.drop(1)
                subPathSegments = when {
                    urlSub.isNotEmpty() -> urlSub
                    rootConfigSegments.isEmpty() -> emptyList()
                    rootConfigSegments.first().equals(shareName, ignoreCase = true) ->
                        rootConfigSegments.drop(1)
                    else -> rootConfigSegments
                }
            } else if (domainOrShareRaw.isNotBlank()) {
                val parts = domainOrShareRaw.replace('\\', '/')
                    .split('/')
                    .map { SmbUriAndHostResolver.sanitizeNdrString(it) }
                    .filter { it.isNotBlank() }
                shareName = parts.lastOrNull()
                    ?: throw IllegalArgumentException("SMB share name missing in domainOrShare.")
                subPathSegments = when {
                    rootConfigSegments.isEmpty() -> emptyList()
                    rootConfigSegments.first().equals(shareName, ignoreCase = true) ->
                        rootConfigSegments.drop(1)
                    else -> rootConfigSegments
                }
            } else if (rootConfigSegments.isNotEmpty()) {
                shareName = rootConfigSegments.first()
                subPathSegments = rootConfigSegments.drop(1)
            } else {
                shareName = ""
                subPathSegments = emptyList()
            }

            return SmbEndpointSpec(
                host = host,
                port = port,
                shareName = SmbUriAndHostResolver.sanitizeNdrString(shareName),
                rootSubPath = subPathSegments.joinToString("/")
            )
        }
    }
}

object SmbClientConfigFactory {

    const val SMB_BUFFER_SIZE_BYTES = 1024 * 1024 // 1 MiB SMB3 read/write buffers
    const val SMB_TRANSACT_BUFFER_SIZE_BYTES = 262_144 // 256 KiB QUERY_DIRECTORY transact page size
    const val SMB_IO_TIMEOUT_SECONDS = 60L
    private const val STATUS_PATH_NOT_COVERED_CODE = 0xC0000257L
    private const val STATUS_FS_DRIVER_REQUIRED_CODE = 0xC000019CL

    val SUPPORTED_DIALECTS: List<SMB2Dialect> = listOf(
        SMB2Dialect.SMB_3_1_1,
        SMB2Dialect.SMB_3_0_2,
        SMB2Dialect.SMB_3_0,
        SMB2Dialect.SMB_2_1,
        SMB2Dialect.SMB_2_0_2
    )

    fun buildSmbConfig(
        securityProvider: SecurityProvider,
        isLocalTier: Boolean,
        dfsEnabled: Boolean = false,
        socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
    ): SmbConfig {
        val connectTimeoutMs = if (isLocalTier) 3_500 else 4_000
        // Note: Do NOT call .withNegotiatedBufferSize() after .withBufferSize(...), because
        // smbj-0.15.0 overwrites read/write/transact sizes with Integer.MAX_VALUE.
        return SmbConfig.builder()
            .withSecurityProvider(securityProvider)
            .withDialects(SUPPORTED_DIALECTS)
            .withMultiProtocolNegotiate(true)
            .withBufferSize(SMB_BUFFER_SIZE_BYTES)
            .withReadBufferSize(SMB_BUFFER_SIZE_BYTES)
            .withWriteBufferSize(SMB_BUFFER_SIZE_BYTES)
            .withTransactBufferSize(SMB_TRANSACT_BUFFER_SIZE_BYTES)
            .withSocketFactory(
                DirectLiteralSmbSocketFactory(
                    connectTimeoutMs = connectTimeoutMs,
                    socketBinder = socketBinder,
                    tier = if (isLocalTier) 1 else 2
                )
            )
            .withSigningEnabled(true)
            .withEncryptData(false)
            .withDfsEnabled(dfsEnabled)
            .withSoTimeout(0L, TimeUnit.MILLISECONDS)
            .withTimeout(SMB_IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withTransactTimeout(SMB_IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withReadTimeout(SMB_IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withWriteTimeout(SMB_IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    /**
     * [SocketFactory] that resolves numeric IPv4/IPv6 literals via
     * [SmbNetBiosHostResolver.parseNumericInetAddressOrNull] (`InetAddress.getByAddress(host, bytes)`),
     * enforces Android 17 `ACCESS_LOCAL_NETWORK`, routes non-VPN LAN sockets cleanly onto
     * `TRANSPORT_WIFI` / `TRANSPORT_ETHERNET` via [LanAwareNetworkSocketBinder], and tunes
     * `TCP_NODELAY` + `SO_KEEPALIVE` strictly **after** `connect()` (with zero pre-connect buffer
     * size overrides that can break window auto-tuning or mobile/Wi-Fi handoffs).
     */
    internal class DirectLiteralSmbSocketFactory(
        private val connectTimeoutMs: Int = 5_000,
        private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default,
        private val tier: Int = 1
    ) : SocketFactory() {

        override fun createSocket(): Socket = socketBinder.createPreConnectAwareSocket(tier = tier)

        override fun createSocket(host: String, port: Int): Socket {
            val addr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
            return connectAndTune(addr, port, localBind = null)
        }

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int
        ): Socket {
            val addr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
            return connectAndTune(addr, port, localBind = InetSocketAddress(localHost, localPort))
        }

        override fun createSocket(host: InetAddress, port: Int): Socket =
            connectAndTune(host, port, localBind = null)

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = connectAndTune(address, port, localBind = InetSocketAddress(localAddress, localPort))

        private fun connectAndTune(
            address: InetAddress,
            port: Int,
            localBind: InetSocketAddress?
        ): Socket {
            val socket = socketBinder.connectTcpSocket(
                targetAddress = address,
                port = port,
                connectTimeoutMs = connectTimeoutMs,
                localBind = localBind,
                tier = tier
            )
            applyPostConnectOptions(socket)
            return socket
        }

        companion object {
            internal fun applyPostConnectOptions(socket: Socket) {
                runCatching { socket.soTimeout = 0 }
                runCatching { socket.tcpNoDelay = true }
                runCatching { socket.keepAlive = true }
            }
        }
    }

    /**
     * Returns true only when an SMB operation explicitly signals a DFS referral is required
     * (`STATUS_PATH_NOT_COVERED` / `STATUS_FS_DRIVER_REQUIRED`).
     */
    fun isDfsReferralRequiredError(throwable: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var current: Throwable? = throwable
        while (current != null && seen.add(current)) {
            if (current is SMBApiException) {
                if (current.status == NtStatus.STATUS_PATH_NOT_COVERED ||
                    current.statusCode == STATUS_PATH_NOT_COVERED_CODE ||
                    current.statusCode == STATUS_FS_DRIVER_REQUIRED_CODE
                ) {
                    return true
                }
            }
            val next = when (current) {
                is InvocationTargetException -> current.targetException ?: current.cause
                is ExecutionException -> current.cause
                else -> current.cause
            }
            current = next
        }
        return false
    }

    fun buildAuthenticationContext(
        config: RemoteServiceConfig,
        shareName: String? = null
    ): AuthenticationContext {
        val rawUser = config.username.trim()
        val password = config.password
        val domainOrShare = SmbUriAndHostResolver.sanitizeNdrString(config.domainOrShare)
        val (user, domain) = when {
            rawUser.contains('\\') -> {
                rawUser.substringAfter('\\') to rawUser.substringBefore('\\')
            }
            rawUser.contains('@') -> {
                rawUser.substringBefore('@') to rawUser.substringAfter('@')
            }
            else -> {
                val explicitSmbDomain = config.smbDomain.trim()
                val derivedDomain = when {
                    explicitSmbDomain.isNotEmpty() -> explicitSmbDomain
                    domainOrShare.contains('\\') -> domainOrShare.substringBefore('\\')
                    domainOrShare.contains('/') -> domainOrShare.substringBefore('/')
                    else -> ""
                }
                rawUser to derivedDomain
            }
        }
        if (user.isNotBlank()) {
            return AuthenticationContext(user, password.toCharArray(), domain)
        }
        if (config.allowKeylessLocalAuth) {
            return AuthenticationContext.guest()
        }
        throw IllegalStateException(
            "SMB credentials are missing; configure username/password or enable Guest / Local access."
        )
    }
}
