package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.security.SecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val smbMainThreadCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private fun isRunningOnAndroidMainThread(): Boolean =
    runCatching { android.os.Looper.getMainLooper()?.thread === Thread.currentThread() }
        .getOrDefault(false)

/**
 * Minimal handle for one authenticated SMB connection + session + share, as seen by
 * [SmbSessionPool]. Production uses [SmbjShareTransport]; unit tests inject an in-memory fake so
 * pool concurrency (acquire/release, dead-session eviction, reconnect single-flight, idle teardown)
 * can be exercised without a real SMB server.
 */
internal interface SmbShareTransport {
    val negotiatedDialect: SMB2Dialect
    val negotiatedMaxReadSize: Int
    val negotiatedMaxWriteSize: Int

    /** The SMBJ share used for file I/O. In-memory test transports have none and throw. */
    val diskShare: DiskShare

    /** True while both the TCP connection and the share tree-connect are still usable. */
    fun isConnected(): Boolean

    suspend fun isConnectedAsync(): Boolean = withContext(Dispatchers.IO) { isConnected() }

    /** Releases share, session, connection and client. May be called once by the pool. */
    fun close()

    suspend fun closeAsync() = withContext(Dispatchers.IO) { close() }
}

/** Opens new [SmbShareTransport]s for the pool; the single point where SMBJ is touched. */
internal fun interface SmbTransportFactory {
    @Throws(IOException::class)
    fun connect(
        key: SmbSessionPool.PoolKey,
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig
    ): SmbShareTransport

    suspend fun connectAsync(
        key: SmbSessionPool.PoolKey,
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig
    ): SmbShareTransport = withContext(Dispatchers.IO) { connect(key, spec, config) }
}

/** Production [SmbShareTransport] backed by SMBJ. */
internal class SmbjShareTransport(
    private val client: SMBClient,
    private val connection: Connection,
    private val session: Session,
    override val diskShare: DiskShare,
    override val negotiatedDialect: SMB2Dialect,
    override val negotiatedMaxReadSize: Int,
    override val negotiatedMaxWriteSize: Int
) : SmbShareTransport {

    override fun isConnected(): Boolean = connection.isConnected && diskShare.isConnected

    override fun close() {
        if (isRunningOnAndroidMainThread()) {
            smbMainThreadCloseScope.launch { closeBlocking() }
        } else {
            closeBlocking()
        }
    }

    private fun closeBlocking() {
        runCatching { diskShare.close() }
        runCatching { session.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }
}

/** Production [SmbTransportFactory]: SMB2/SMB3 over SMBJ with NTLMv2 auth and the hybrid AES provider. */
internal class SmbjTransportFactory(
    private val securityProvider: SecurityProvider
) : SmbTransportFactory {

    override fun connect(
        key: SmbSessionPool.PoolKey,
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig
    ): SmbShareTransport {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(spec.host)
            .takeIf { it.isNotBlank() }
            ?: throw IOException("Missing host in SMB endpoint.")
        val cleanShareName = SmbUriAndHostResolver.sanitizeNdrString(spec.shareName)
            .trim('/', '\\')
        require(cleanShareName.isNotEmpty()) {
            "SMB share name is blank; select a share before connecting."
        }
        require(!cleanShareName.equals("IPC$", ignoreCase = true)) {
            "IPC$ PipeShare must never be pooled in SmbSessionPool."
        }
        var useDfs = key.dfsEnabled
        var retriedNonDisk = false
        while (true) {
            val smbConfig = SmbClientConfigFactory.buildSmbConfig(
                securityProvider = securityProvider,
                isLocalTier = key.isLocalTier,
                dfsEnabled = useDfs
            )
            val client = SMBClient(smbConfig)
            var connection: Connection? = null
            var session: Session? = null
            var diskShare: DiskShare? = null
            var rawShare: com.hierynomus.smbj.share.Share? = null
            try {
                val connectHost = SmbNetBiosHostResolver.resolveConnectHost(cleanHost, listOf(config))
                connection = client.connect(connectHost, spec.port)
                val authContext = SmbClientConfigFactory.buildAuthenticationContext(config, cleanShareName)
                session = connection.authenticate(authContext)
                rawShare = session.connectShare(cleanShareName)
                if (rawShare !is DiskShare) {
                    val actualType = rawShare?.javaClass?.simpleName ?: "null"
                    runCatching { rawShare?.close() }
                    rawShare = null
                    runCatching { session.close() }
                    session = null
                    runCatching { connection.close() }
                    connection = null
                    runCatching { client.close() }
                    if (!retriedNonDisk) {
                        retriedNonDisk = true
                        continue
                    }
                    throw IOException("SMB share '$cleanShareName' is not a DiskShare (got $actualType).")
                }
                diskShare = rawShare
                val negotiated = runCatching {
                    diskShare.treeConnect?.negotiatedProtocol ?: connection.negotiatedProtocol
                }.getOrNull()
                val dialect = negotiated?.dialect ?: SMB2Dialect.SMB_2_1
                val maxRead = (negotiated?.maxReadSize ?: 0).takeIf { it > 0 } ?: 65_536
                val maxWrite = (negotiated?.maxWriteSize ?: 0).takeIf { it > 0 } ?: 65_536

                return SmbjShareTransport(
                    client = client,
                    connection = connection,
                    session = session,
                    diskShare = diskShare,
                    negotiatedDialect = dialect,
                    negotiatedMaxReadSize = maxRead,
                    negotiatedMaxWriteSize = maxWrite
                )
            } catch (t: Throwable) {
                runCatching { diskShare?.close() }
                runCatching { rawShare?.close() }
                runCatching { session?.close() }
                runCatching { connection?.close() }
                runCatching { client.close() }
                if (!useDfs && SmbClientConfigFactory.isDfsReferralRequiredError(t)) {
                    useDfs = true
                    continue
                }
                throw t
            }
        }
    }
}
