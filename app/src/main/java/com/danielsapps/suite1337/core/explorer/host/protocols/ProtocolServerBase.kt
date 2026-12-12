package com.danielsapps.suite1337.core.explorer.host.protocols

import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

interface HostServerEventSink {
    fun onClientConnected(client: ConnectedClientInfo)
    fun onClientUpdated(clientId: String, username: String? = null, bytesDelta: Long = 0L)
    fun onClientDisconnected(clientId: String)
    fun onTransferActivity(bytesDelta: Long = 0L)
    fun onLog(protocol: LanProtocol, level: String, message: String)
}

interface LanProtocolServer {
    val protocol: LanProtocol
    val boundPort: Int
    fun start()
    fun stop()
}

internal object LanAuthMatcher {
    private fun sha256(value: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))

    fun verifyCredentials(
        expectedUser: String,
        expectedPass: String,
        providedUser: String,
        providedPass: String
    ): Boolean {
        val uOk = MessageDigest.isEqual(sha256(expectedUser), sha256(providedUser))
        val pOk = MessageDigest.isEqual(sha256(expectedPass), sha256(providedPass))
        return uOk && pOk
    }
}
