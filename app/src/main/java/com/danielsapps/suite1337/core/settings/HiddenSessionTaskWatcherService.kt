package com.danielsapps.suite1337.core.settings

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.danielsapps.suite1337.VideoEditorApplication

/**
 * Lightweight non-sticky service started strictly while hidden `.nomedia` folders are visible
 * or [PrivacyLockManager] is unlocked under [HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED].
 * Receives [onTaskRemoved] when the user swipes the task away from Android Recents, hides/locks
 * hidden content immediately, and stops itself. Zero idle RAM footprint when hidden.
 */
class HiddenSessionTaskWatcherService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching {
            (application as? VideoEditorApplication)?.container?.onAppTaskCompletelyClosed(
                isChangingConfigurations = false
            )
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        fun syncActiveState(context: Context, shouldRun: Boolean) {
            val intent = Intent(context, HiddenSessionTaskWatcherService::class.java)
            runCatching {
                if (shouldRun) {
                    context.startService(intent)
                } else {
                    context.stopService(intent)
                }
            }
        }
    }
}
