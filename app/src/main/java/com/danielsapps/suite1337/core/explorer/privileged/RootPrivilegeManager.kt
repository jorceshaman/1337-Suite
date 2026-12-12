package com.danielsapps.suite1337.core.explorer.privileged

import android.content.Context
import com.danielsapps.suite1337.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class RootStatus(val label: String) {
    DISABLED("Opt-In Disabled"),
    UNVERIFIED("Opt-In Ready (Tap Verify Root)"),
    CHECKING("Checking su access…"),
    GRANTED("Root Granted (UID 0)"),
    DENIED_OR_UNAVAILABLE("Root Denied or Unavailable")
}

/**
 * Strictly opt-in Root coordinator. Never probes `su` automatically unless
 * `explorerEnableRoot` is enabled and the user invokes verification or opens Root storage.
 */
class RootPrivilegeManager(
    val daemon: SuShellDaemon = SuShellDaemon(),
    private val context: Context? = null,
    private val onStatusChanged: () -> Unit = {}
) {
    private val _status = MutableStateFlow(RootStatus.DISABLED)
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var optInEnabled = false

    fun hasSuBinaryHint(): Boolean {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        )
        return candidates.any { File(it).exists() }
    }

    fun setOptInEnabled(enabled: Boolean) {
        optInEnabled = enabled
        if (!enabled) {
            disconnect()
            return
        }
        if (_status.value == RootStatus.DISABLED) {
            _status.value = RootStatus.UNVERIFIED
            _lastError.value = null
            onStatusChanged()
        }
    }

    suspend fun verifyAndConnect(): Boolean = withContext(Dispatchers.IO) {
        if (!optInEnabled) {
            _status.value = RootStatus.DISABLED
            return@withContext false
        }
        _status.value = RootStatus.CHECKING
        _lastError.value = null
        val ok = daemon.isRootAvailable()
        _status.value = if (ok) {
            RootStatus.GRANTED
        } else {
            _lastError.value = context?.getString(R.string.privileged_root_unavailable)
                ?: "Root (su) access is not available or was denied on this device."
            RootStatus.DENIED_OR_UNAVAILABLE
        }
        onStatusChanged()
        ok
    }

    fun disconnect() {
        daemon.close()
        _status.value = if (optInEnabled) RootStatus.UNVERIFIED else RootStatus.DISABLED
        _lastError.value = null
        onStatusChanged()
    }

    fun disconnectIfIdle(
        idleTtlMs: Long = 300_000L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val closed = daemon.closeIfIdle(idleTtlMs = idleTtlMs, nowMs = nowMs)
        if (closed && _status.value == RootStatus.GRANTED) {
            _status.value = RootStatus.UNVERIFIED
            onStatusChanged()
        }
        return closed
    }
}
