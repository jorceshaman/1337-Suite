package com.danielsapps.suite1337.core.remote.network

import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient

/**
 * SHA-256 X.509 certificate fingerprint pinning, TLS 1.3 `X25519MLKEM768` readiness, optional
 * per-server classical TLS fallback (for legacy middleboxes that reject oversized PQ ClientHello
 * records), and negotiated TLS session recording shared across OkHttp, HttpsURLConnection, FTPS,
 * WebDAV, and `DefaultNetworkEndpointProber`.
 */
object RemoteTlsPinning {

    private val CLASSICAL_NAMED_GROUPS = arrayOf("x25519", "secp256r1", "secp384r1")

    /**
     * Wrapping [SSLSocketFactory] that disables hybrid post-quantum TLS 1.3 groups (`X25519MLKEM768`)
     * by configuring classical named groups via `SSLParameters.setNamedGroups` when supported by
     * the runtime, and otherwise falling back to `TLSv1.2` so legacy firewalls/middleboxes succeed.
     */
    class ClassicalTlsFallbackSocketFactory(
        private val delegate: SSLSocketFactory
    ) : SSLSocketFactory() {

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            configureSocket(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String?, port: Int): Socket =
            configureSocket(delegate.createSocket(host, port))

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            configureSocket(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            configureSocket(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int
        ): Socket = configureSocket(delegate.createSocket(address, port, localAddress, localPort))

        override fun createSocket(): Socket = configureSocket(delegate.createSocket())

        companion object {
            fun configureSocket(socket: Socket): Socket {
                if (socket is SSLSocket) {
                    val restrictedGroups = applyClassicalNamedGroups(socket)
                    if (!restrictedGroups) {
                        val tls12Only = socket.supportedProtocols
                            .filter { it.equals("TLSv1.2", ignoreCase = true) }
                            .toTypedArray()
                        if (tls12Only.isNotEmpty()) {
                            socket.enabledProtocols = tls12Only
                        }
                    }
                }
                return socket
            }

            fun applyClassicalNamedGroups(socket: SSLSocket): Boolean {
                val params: SSLParameters = socket.sslParameters ?: return false
                val setNamedGroupsOk = runCatching {
                    val method = params.javaClass.getMethod("setNamedGroups", Array<String>::class.java)
                    method.invoke(params, CLASSICAL_NAMED_GROUPS)
                    socket.sslParameters = params
                    true
                }.getOrDefault(false)
                if (setNamedGroupsOk) return true
                return runCatching {
                    val method = socket.javaClass.getMethod("setCurves", Array<String>::class.java)
                    method.invoke(socket, CLASSICAL_NAMED_GROUPS)
                    true
                }.getOrDefault(false)
            }
        }
    }

    /**
     * Lightweight delegating [SSLSocketFactory] capturing the last negotiated TLS protocol & cipher
     * suite for display in the Settings *"Test Connection"* `StatusBadgeChip`.
     */
    class SessionRecordingSslSocketFactory(
        private val delegate: SSLSocketFactory
    ) : SSLSocketFactory() {

        private val lastSocket = AtomicReference<SSLSocket?>(null)

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            record(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String?, port: Int): Socket =
            record(delegate.createSocket(host, port))

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            record(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            record(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress?,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int
        ): Socket = record(delegate.createSocket(address, port, localAddress, localPort))

        override fun createSocket(): Socket = record(delegate.createSocket())

        private fun record(socket: Socket): Socket {
            if (socket is SSLSocket) {
                lastSocket.set(socket)
            }
            return socket
        }

        fun describeNegotiatedTls(): String? {
            val session = runCatching { lastSocket.get()?.session }.getOrNull() ?: return null
            return formatSessionSummary(session)
        }
    }

    fun formatSessionSummary(session: SSLSession?): String? {
        if (session == null) return null
        val protocol = session.protocol?.takeIf {
            it.isNotBlank() && !it.equals("NONE", ignoreCase = true)
        } ?: return null
        val cipher = session.cipherSuite?.takeIf {
            it.isNotBlank() &&
                !it.equals("NONE", ignoreCase = true) &&
                !it.equals("SSL_NULL_WITH_NULL_NULL", ignoreCase = true)
        } ?: return protocol
        return "$protocol • $cipher"
    }

    fun computeCertSha256Bytes(cert: X509Certificate): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded)

    fun formatColonHex(bytes: ByteArray): String =
        bytes.joinToString(":") { "%02X".format(Locale.US, it) }

    fun computeCertSha256ColonHex(cert: X509Certificate): String =
        formatColonHex(computeCertSha256Bytes(cert))

    fun parseFingerprintBytes(raw: String): ByteArray? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val stripped = trimmed
            .removePrefix("SHA256:")
            .removePrefix("sha256:")
            .removePrefix("SHA-256:")
            .removePrefix("sha-256:")
            .trim()
        val hexCandidate = stripped.replace(":", "").replace("-", "").replace(" ", "")
        if (hexCandidate.length == 64 && hexCandidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(32) { i ->
                hexCandidate.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
        return runCatching {
            val padded = when (stripped.length % 4) {
                2 -> "$stripped=="
                3 -> "$stripped="
                else -> stripped
            }
            Base64.getDecoder().decode(padded).takeIf { it.size == 32 }
        }.getOrNull()
    }

    fun matchesPinnedFingerprint(cert: X509Certificate, pinnedRaw: String): Boolean {
        val expected = parseFingerprintBytes(pinnedRaw) ?: return false
        val actual = computeCertSha256Bytes(cert)
        return MessageDigest.isEqual(expected, actual)
    }

    fun createTrustManager(
        pinnedFingerprint: String,
        allowUnverifiedSelfSigned: Boolean = false
    ): X509TrustManager {
        val cleanPin = pinnedFingerprint.trim()
        if (cleanPin.isNotEmpty()) {
            val expectedBytes = parseFingerprintBytes(cleanPin)
                ?: throw IllegalArgumentException("Invalid SHA-256 certificate fingerprint: $cleanPin")
            return object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    if (chain.isNullOrEmpty()) {
                        throw CertificateException("Server presented an empty TLS certificate chain.")
                    }
                    val matchedIdx = chain.indexOfFirst { cert ->
                        MessageDigest.isEqual(expectedBytes, computeCertSha256Bytes(cert))
                    }
                    if (matchedIdx < 0) {
                        val actualHex = computeCertSha256ColonHex(chain[0])
                        throw CertificateException(
                            "TLS certificate fingerprint mismatch: expected ${formatColonHex(expectedBytes)}, got $actualHex"
                        )
                    }
                    try {
                        for (i in 0 until matchedIdx) {
                            chain[i].checkValidity()
                            chain[i].verify(chain[i + 1].publicKey)
                        }
                        chain[matchedIdx].checkValidity()
                    } catch (ce: CertificateException) {
                        throw ce
                    } catch (e: Exception) {
                        throw CertificateException("TLS certificate chain verification failed: ${e.message}", e)
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        }

        if (allowUnverifiedSelfSigned) {
            return object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        }

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as java.security.KeyStore?)
        }
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    fun buildSslContext(
        pinnedFingerprint: String,
        allowUnverifiedSelfSigned: Boolean = false
    ): SSLContext {
        val tm = createTrustManager(
            pinnedFingerprint = pinnedFingerprint,
            allowUnverifiedSelfSigned = allowUnverifiedSelfSigned
        )
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
    }

    fun buildSslSocketFactory(
        pinnedFingerprint: String,
        allowUnverifiedSelfSigned: Boolean = false,
        useClassicalTlsFallback: Boolean = false
    ): SSLSocketFactory {
        val base = buildSslContext(
            pinnedFingerprint = pinnedFingerprint,
            allowUnverifiedSelfSigned = allowUnverifiedSelfSigned
        ).socketFactory
        return if (useClassicalTlsFallback) {
            ClassicalTlsFallbackSocketFactory(base)
        } else {
            base
        }
    }

    fun applyToHttpsConnection(
        conn: HttpsURLConnection,
        pinnedFingerprint: String,
        useClassicalTlsFallback: Boolean = false
    ) {
        if (pinnedFingerprint.isNotBlank() || useClassicalTlsFallback) {
            conn.sslSocketFactory = buildSslSocketFactory(
                pinnedFingerprint = pinnedFingerprint,
                useClassicalTlsFallback = useClassicalTlsFallback
            )
        }
        buildHostnameVerifier(pinnedFingerprint)?.let { verifier ->
            conn.hostnameVerifier = verifier
        }
    }

    /**
     * Configures OkHttp to keep [ConnectionSpec.MODERN_TLS] (`TLS_1_3`) with unpinned named groups
     * so Android Conscrypt negotiates `X25519MLKEM768` by default. When [useClassicalTlsFallback]
     * is `true`, wraps the socket factory in [ClassicalTlsFallbackSocketFactory].
     */
    fun configureOkHttpTls(
        builder: OkHttpClient.Builder,
        pinnedFingerprint: String = "",
        useClassicalTlsFallback: Boolean = false,
        allowCleartext: Boolean = false
    ): OkHttpClient.Builder {
        val specs = if (allowCleartext) {
            listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT)
        } else {
            listOf(ConnectionSpec.MODERN_TLS)
        }
        builder.connectionSpecs(specs)
        if (pinnedFingerprint.isNotBlank() || useClassicalTlsFallback) {
            val tm = createTrustManager(pinnedFingerprint = pinnedFingerprint)
            val factory = buildSslSocketFactory(
                pinnedFingerprint = pinnedFingerprint,
                useClassicalTlsFallback = useClassicalTlsFallback
            )
            builder.sslSocketFactory(factory, tm)
            buildHostnameVerifier(pinnedFingerprint)?.let { hv ->
                builder.hostnameVerifier(hv)
            }
        }
        return builder
    }

    fun buildHostnameVerifier(pinnedFingerprint: String): HostnameVerifier? {
        val cleanPin = pinnedFingerprint.trim()
        if (cleanPin.isEmpty()) return null
        return HostnameVerifier { _: String, session: SSLSession ->
            runCatching {
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate ?: return@runCatching false
                matchesPinnedFingerprint(leaf, cleanPin)
            }.getOrDefault(false)
        }
    }
}
