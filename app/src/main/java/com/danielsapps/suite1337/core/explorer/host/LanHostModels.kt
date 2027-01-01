package com.danielsapps.suite1337.core.explorer.host

import java.net.InetAddress

enum class LanProtocol(
    val id: String,
    val label: String,
    val defaultPort: Int,
    val privilegedPort: Int
) {
    FTP("ftp", "FTP / FTPS", 2121, 21),
    WEBDAV("webdav", "WebDAV / Browser", 8080, 80),
    SMB("smb", "SMB2 / SMB3 Share", 4445, 445)
}

data class LanServerConfig(
    val scopedRootPath: String,
    val enableFtp: Boolean = true,
    val ftpPort: Int = 2121,
    val requireFtpsTls: Boolean = false,
    val enableWebDav: Boolean = true,
    val webDavPort: Int = 8080,
    val enableSmb: Boolean = true,
    val smbPort: Int = 4445,
    val smbShareName: String = "Suite1337",
    val readOnly: Boolean = true,
    val requireAuth: Boolean = true,
    val allowAnonymousRead: Boolean = false,
    val username: String = "suite1337",
    val password: String = "",
    val idleTimeoutMinutes: Int = 15,
    val rootPortForwarding: Boolean = false,
    val allowLoopbackForTesting: Boolean = false
)

data class LanNetworkInterfaceInfo(
    val interfaceName: String,
    val displayLabel: String,
    val ipv4Address: String,
    val address: InetAddress
)

data class TlsCertificateSummary(
    val subjectDn: String,
    val sha256Fingerprint: String,
    val sha1Fingerprint: String,
    val validFromMs: Long,
    val validUntilMs: Long,
    val sanSummary: String
)

data class ConnectedClientInfo(
    val id: String,
    val protocol: LanProtocol,
    val remoteAddress: String,
    val username: String,
    val connectedAtMs: Long,
    val lastActivityMs: Long,
    val bytesTransferred: Long = 0L
)

data class LanServerLogEntry(
    val timestampMs: Long,
    val protocol: LanProtocol?,
    val level: String,
    val message: String
)

enum class LanServerStatus {
    STOPPED,
    STARTING,
    RUNNING,
    ERROR
}

data class LanServerState(
    val status: LanServerStatus = LanServerStatus.STOPPED,
    val activeLanInterface: LanNetworkInterfaceInfo? = null,
    val availableInterfaces: List<LanNetworkInterfaceInfo> = emptyList(),
    val ftpUrl: String? = null,
    val ftpsUrl: String? = null,
    val webDavUrl: String? = null,
    val smbUrl: String? = null,
    val tlsCertificate: TlsCertificateSummary? = null,
    val connectedClients: List<ConnectedClientInfo> = emptyList(),
    val eventLog: List<LanServerLogEntry> = emptyList(),
    val startedAtMs: Long? = null,
    val idleShutdownAtMs: Long? = null,
    val fgsUsedLast24hMs: Long = 0L,
    val fgsDailyBudgetMs: Long = SIX_HOURS_MS,
    val rootPortForwardingActive: Boolean = false,
    val errorMessage: String? = null,
    val webDropActive: Boolean = false,
    val webDropUrl: String? = null,
    val webDropPin: String? = null,
    val webDropExpiresAtMs: Long? = null,
    val webDropReceivedCount: Int = 0,
    val webDropClipboardText: String = ""
) {
    val isRunning: Boolean get() = status == LanServerStatus.RUNNING || status == LanServerStatus.STARTING

    companion object {
        const val SIX_HOURS_MS = 6L * 60L * 60L * 1000L
    }
}
