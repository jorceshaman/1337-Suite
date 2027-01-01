package com.danielsapps.suite1337.core.media.booster

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.audiofx.AudioEffect

/**
 * Dynamically registered receiver tracking external media/browser/video app audio sessions
 * (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION`)
 * and sudden headphone disconnects (`ACTION_AUDIO_BECOMING_NOISY`).
 */
class ExternalAudioSessionReceiver(
    private val ownPackageName: String,
    private val onSessionOpen: (sessionId: Int, packageName: String) -> Unit,
    private val onSessionClose: (sessionId: Int) -> Unit,
    private val onBecomingNoisy: () -> Unit
) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
        val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME).orEmpty()
        dispatchAction(
            action = action,
            sessionId = sessionId,
            packageName = pkg,
            ownPackageName = ownPackageName,
            onSessionOpen = onSessionOpen,
            onSessionClose = onSessionClose,
            onBecomingNoisy = onBecomingNoisy
        )
    }

    companion object {
        fun buildIntentFilter(): IntentFilter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }

        fun dispatchAction(
            action: String?,
            sessionId: Int,
            packageName: String,
            ownPackageName: String,
            onSessionOpen: (sessionId: Int, packageName: String) -> Unit,
            onSessionClose: (sessionId: Int) -> Unit,
            onBecomingNoisy: () -> Unit
        ) {
            when (action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    if (sessionId <= 0) return
                    if (packageName.isNotBlank() && packageName.equals(ownPackageName, ignoreCase = true)) return
                    onSessionOpen(sessionId, packageName)
                }
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    if (sessionId <= 0) return
                    onSessionClose(sessionId)
                }
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    onBecomingNoisy()
                }
            }
        }
    }
}
