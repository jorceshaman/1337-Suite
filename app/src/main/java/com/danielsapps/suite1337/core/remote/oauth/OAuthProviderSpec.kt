package com.danielsapps.suite1337.core.remote.oauth

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import java.util.Locale

/**
 * Pure-Kotlin OAuth 2.0 Authorization Code + PKCE provider metadata.
 *
 * Consumer cloud drives supported: Google Drive, Dropbox, Microsoft OneDrive, and Box.
 * (Strictly excludes MEGA.)
 */
data class OAuthProviderSpec(
    val serviceId: RemoteServiceId,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    val defaultScopes: String,
    val extraAuthParams: Map<String, String> = emptyMap(),
    val supportsClientSecret: Boolean = true
) {
    companion object {
        const val DEFAULT_APPLICATION_ID = "com.danielsapps.suite1337"
        const val REDIRECT_HOST = "oauth2redirect"

        fun buildRedirectUri(applicationId: String = DEFAULT_APPLICATION_ID): String {
            val cleanId = applicationId.trim().ifBlank { DEFAULT_APPLICATION_ID }
            return "$cleanId://$REDIRECT_HOST"
        }

        fun isOAuthRedirectUri(
            rawUri: String?,
            applicationId: String = DEFAULT_APPLICATION_ID
        ): Boolean {
            val clean = rawUri?.trim().orEmpty()
            if (clean.isEmpty()) return false
            val cleanId = applicationId.trim().ifBlank { DEFAULT_APPLICATION_ID }.lowercase(Locale.US)
            val lower = clean.lowercase(Locale.US)
            return lower.startsWith("$cleanId://$REDIRECT_HOST") ||
                lower.startsWith("$cleanId:/$REDIRECT_HOST")
        }

        fun forService(
            serviceId: RemoteServiceId,
            config: RemoteServiceConfig = RemoteServiceConfig(serviceId)
        ): OAuthProviderSpec = when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE -> OAuthProviderSpec(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth",
                tokenEndpoint = "https://oauth2.googleapis.com/token",
                revocationEndpoint = "https://oauth2.googleapis.com/revoke",
                defaultScopes = "https://www.googleapis.com/auth/drive",
                extraAuthParams = mapOf(
                    "access_type" to "offline",
                    "prompt" to "consent",
                    "include_granted_scopes" to "true"
                ),
                supportsClientSecret = true
            )
            RemoteServiceId.DROPBOX -> OAuthProviderSpec(
                serviceId = RemoteServiceId.DROPBOX,
                authorizationEndpoint = "https://www.dropbox.com/oauth2/authorize",
                tokenEndpoint = "https://api.dropboxapi.com/oauth2/token",
                revocationEndpoint = "https://api.dropboxapi.com/2/auth/token/revoke",
                defaultScopes = "files.metadata.read files.metadata.write files.content.read files.content.write account_info.read",
                extraAuthParams = mapOf("token_access_type" to "offline"),
                supportsClientSecret = true
            )
            RemoteServiceId.ONEDRIVE -> {
                val tenant = config.oauthTenantId.trim().ifBlank { "common" }
                OAuthProviderSpec(
                    serviceId = RemoteServiceId.ONEDRIVE,
                    authorizationEndpoint = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/authorize",
                    tokenEndpoint = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/token",
                    revocationEndpoint = null,
                    defaultScopes = "offline_access Files.ReadWrite.All User.Read",
                    extraAuthParams = mapOf("prompt" to "select_account"),
                    supportsClientSecret = true
                )
            }
            RemoteServiceId.BOX -> OAuthProviderSpec(
                serviceId = RemoteServiceId.BOX,
                authorizationEndpoint = "https://account.box.com/api/oauth2/authorize",
                tokenEndpoint = "https://api.box.com/oauth2/token",
                revocationEndpoint = "https://api.box.com/oauth2/revoke",
                defaultScopes = "root_readwrite",
                extraAuthParams = emptyMap(),
                supportsClientSecret = true
            )
            else -> throw IllegalArgumentException("${serviceId.displayName} does not support OAuth2 PKCE.")
        }
    }
}
