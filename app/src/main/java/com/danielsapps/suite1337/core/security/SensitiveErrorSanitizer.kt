package com.danielsapps.suite1337.core.security

/**
 * Strips credentials, OAuth tokens, query secrets, authorization headers, private IP/port
 * endpoints, and raw URLs from exception messages before persisting them into Room/DataStore
 * history tables or presenting them in UI error banners.
 */
object SensitiveErrorSanitizer {

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(Authorization\s*:\s*)?(Bearer|Basic|AWS4-HMAC-SHA256)\s+[A-Za-z0-9\-._~+/]+=*"""
    )
    private val AUTH_TOKEN_HEADER_REGEX = Regex(
        """(?i)\b(Authorization\s*:\s*Token)\s+[A-Za-z0-9\-._~+/]+=*"""
    )
    private val MEDIABROWSER_TOKEN_REGEX = Regex(
        """(?i)\b(Token\s*=\s*")[^"]*(")"""
    )
    private val EMBY_HEADER_TOKEN_REGEX = Regex(
        """(?i)\b(X-(?:Emby|MediaBrowser)-Token\s*:\s*)[^\s,;]+"""
    )
    private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
        """(?i)(^|[?&;,\s])(key|api_key|apikey|token|access_token|refresh_token|id_token|client_secret|upload_id|sig|signature|X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|password|pass|appPassword|app_password|secret|code_verifier|t|s|p)=([^&\s"'<>]+)"""
    )
    private val NAVIDROME_KEY_TOKEN_REGEX = Regex("""\bnds_[A-Za-z0-9_\-]{6,}""")
    private val URL_WITH_QUERY_OR_USERINFO_REGEX = Regex(
        """(?i)\b(https?|davs?|ftps?|smb|sftp)://(?:[^/@\s"'<>]+@)?([^\s/?#"'<>]+)(/[^\s?#"'<>]*)?(\?[^\s#"'<>]*)?"""
    )
    private val IPV4_WITH_OPTIONAL_PORT_REGEX = Regex(
        """\b(?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?)(?::\d{1,5})?\b"""
    )
    private val JSON_SECRET_FIELD_REGEX = Regex(
        """(?i)("(?:access_token|refresh_token|id_token|api_key|apiKey|token|appPassword|app_password|password|masterKey|secret|client_secret)"\s*:\s*")[^"]*(")"""
    )

    fun sanitizeMessage(raw: String?, maxLen: Int = 280): String? {
        if (raw.isNullOrBlank()) return raw
        var cleaned = raw
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()

        cleaned = AUTH_HEADER_REGEX.replace(cleaned) { mr ->
            val prefix = mr.groupValues[1]
            val scheme = mr.groupValues[2]
            "${prefix}$scheme [redacted]"
        }
        cleaned = AUTH_TOKEN_HEADER_REGEX.replace(cleaned) { mr ->
            "${mr.groupValues[1]} [redacted]"
        }
        cleaned = MEDIABROWSER_TOKEN_REGEX.replace(cleaned) { mr ->
            "${mr.groupValues[1]}[redacted]${mr.groupValues[2]}"
        }
        cleaned = EMBY_HEADER_TOKEN_REGEX.replace(cleaned) { mr ->
            "${mr.groupValues[1]}[redacted]"
        }
        cleaned = JSON_SECRET_FIELD_REGEX.replace(cleaned) { mr ->
            "${mr.groupValues[1]}[redacted]${mr.groupValues[2]}"
        }
        cleaned = URL_WITH_QUERY_OR_USERINFO_REGEX.replace(cleaned) { mr ->
            val scheme = mr.groupValues[1]
            val path = mr.groupValues[3]
            val query = mr.groupValues[4]
            val safePath = if (path.isNotBlank()) "/…" else ""
            val safeQuery = if (query.isNotBlank()) "?[redacted]" else ""
            "$scheme://[redacted]$safePath$safeQuery"
        }
        cleaned = SENSITIVE_QUERY_PARAM_REGEX.replace(cleaned) { mr ->
            "${mr.groupValues[1]}${mr.groupValues[2]}=[redacted]"
        }
        cleaned = IPV4_WITH_OPTIONAL_PORT_REGEX.replace(cleaned, "[redacted-ip]")
        cleaned = NAVIDROME_KEY_TOKEN_REGEX.replace(cleaned, "nds_[redacted]")

        return if (cleaned.length > maxLen) {
            cleaned.take(maxLen.coerceAtLeast(1) - 1) + "…"
        } else {
            cleaned
        }
    }

    fun sanitizeThrowableMessage(t: Throwable, fallback: String = "Operation failed"): String {
        return sanitizeMessage(t.message)?.takeIf { it.isNotBlank() } ?: fallback
    }
}
