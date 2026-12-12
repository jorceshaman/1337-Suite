package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NavidromeAuthLockoutState(
    val isTripped: Boolean = false,
    val errorCode: Int? = null,
    val serverMessage: String? = null,
    val trippedAtMs: Long = 0L
)

/**
 * Hard lockout circuit breaker preventing background workers, Cover Art fetchers, streams,
 * and scrobble flushers from ever auto-retrying Subsonic Error `40` (wrong username/password)
 * or Error `44` (invalid/unsupported API key or token auth) and triggering Navidrome IP bans.
 *
 * Only explicit user credential edits or pressing **"Update Credentials / Retry"** may reset it.
 */
class NavidromeAuthCircuitBreaker(
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()

    /** Bumped on every manual reset so a response to a request sent *before* the reset can never re-trip the breaker. */
    @Volatile
    private var generation = 0L
    private val _state = MutableStateFlow(NavidromeAuthLockoutState())
    val state: StateFlow<NavidromeAuthLockoutState> = _state.asStateFlow()

    val isTripped: Boolean
        get() = _state.value.isTripped

    /** Snapshot taken just before a request is sent; pass it back to [onSubsonicError] with that request's response. */
    fun currentGeneration(): Long = generation

    fun ensurePermitted() {
        val current = _state.value
        if (current.isTripped) {
            val code = current.errorCode ?: 40
            throw NavidromeAuthPausedException(
                errorCode = code,
                message = "Navidrome authentication paused (Subsonic error $code). Update credentials and retry manually."
            )
        }
    }

    fun onSubsonicError(errorCode: Int, rawMessage: String?, requestGeneration: Long = generation) {
        if (errorCode != 40 && errorCode != 44) return
        val sanitized = SensitiveErrorSanitizer.sanitizeMessage(rawMessage)?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            // Stale failure: the user already saved new credentials / pressed Retry after this request left.
            if (requestGeneration != generation) return
            _state.value = NavidromeAuthLockoutState(
                isTripped = true,
                errorCode = errorCode,
                serverMessage = sanitized,
                trippedAtMs = clockMs()
            )
        }
    }

    fun resetForManualRetry() {
        synchronized(lock) {
            generation++
            _state.value = NavidromeAuthLockoutState()
        }
    }
}
