package com.danielsapps.suite1337.core.remote.oauth

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.VideoEditorApplication

/**
 * Lightweight redirect trampoline receiving `${applicationId}://oauth2redirect` callbacks from the
 * system browser / Custom Tabs and forwarding the authorization code & PKCE `state` directly to
 * [OAuth2PkceCoordinator].
 */
class OAuthRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dispatchRedirectIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        dispatchRedirectIntent(intent)
    }

    private fun dispatchRedirectIntent(incoming: Intent?) {
        val rawUri = incoming?.data?.toString()
        if (!rawUri.isNullOrBlank()) {
            runCatching {
                val app = application as? VideoEditorApplication
                app?.container?.oauth2PkceCoordinator?.onRedirectUriReceivedAsync(rawUri)
            }
        }
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(mainIntent) }
        finish()
    }
}
