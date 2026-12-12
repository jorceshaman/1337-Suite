package com.danielsapps.suite1337.core.explorer.host

import com.danielsapps.suite1337.core.explorer.privileged.RootShellBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PortForwardRule(
    val privilegedPort: Int,
    val targetPort: Int,
    val lanIp: String
)

/**
 * Optional Root-only `iptables -t nat` port redirector forwarding standard ports
 * (21 -> 2121, 80 -> 8080, 445 -> 4445) scoped strictly to the bound LAN IPv4 address.
 */
class RootPortForwarder(
    private val shellBridge: RootShellBridge
) {
    private val mutex = Mutex()
    private val activeRules = mutableListOf<PortForwardRule>()

    suspend fun applyForwards(
        lanIpv4: String,
        ftpRedirect: Pair<Int, Int>?,
        webDavRedirect: Pair<Int, Int>?,
        smbRedirect: Pair<Int, Int>?
    ): Result<Boolean> = mutex.withLock {
        clearLocked()
        if (!isValidIpv4(lanIpv4)) {
            return Result.failure(IllegalArgumentException("Invalid LAN IPv4 address for port forwarding."))
        }
        val desired = listOfNotNull(
            ftpRedirect?.takeIf { it.first != it.second }?.let { PortForwardRule(it.first, it.second, lanIpv4) },
            webDavRedirect?.takeIf { it.first != it.second }?.let { PortForwardRule(it.first, it.second, lanIpv4) },
            smbRedirect?.takeIf { it.first != it.second }?.let { PortForwardRule(it.first, it.second, lanIpv4) }
        )
        if (desired.isEmpty()) return Result.success(false)
        for (rule in desired) {
            if (rule.privilegedPort !in 1..65535 || rule.targetPort !in 1..65535) {
                return Result.failure(IllegalArgumentException("Invalid TCP port in port forward rule."))
            }
        }
        if (!shellBridge.isRootAvailable()) {
            return Result.failure(IllegalStateException("Root access is required for standard port forwarding."))
        }

        for (rule in desired) {
            val cmd = "iptables -t nat -A PREROUTING -p tcp -d ${rule.lanIp} --dport ${rule.privilegedPort} -j REDIRECT --to-ports ${rule.targetPort}"
            val res = shellBridge.execute(cmd)
            if (!res.isSuccess) {
                clearLocked()
                return Result.failure(
                    IllegalStateException(res.stderr.ifBlank { "iptables port redirect failed for ${rule.privilegedPort}" })
                )
            }
            activeRules += rule
        }
        Result.success(true)
    }

    suspend fun clearForwards() = mutex.withLock {
        clearLocked()
    }

    private suspend fun clearLocked() {
        for (rule in activeRules) {
            val cmd = "iptables -t nat -D PREROUTING -p tcp -d ${rule.lanIp} --dport ${rule.privilegedPort} -j REDIRECT --to-ports ${rule.targetPort} 2>/dev/null"
            runCatching { shellBridge.execute(cmd) }
        }
        activeRules.clear()
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }
}
