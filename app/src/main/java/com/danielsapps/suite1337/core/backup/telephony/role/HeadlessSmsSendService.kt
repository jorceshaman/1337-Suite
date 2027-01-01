package com.danielsapps.suite1337.core.backup.telephony.role

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Disabled-by-default `RESPOND_VIA_MESSAGE` service required strictly for `RoleManager.ROLE_SMS`
 * eligibility during temporary restore/backup/delete windows. Immediately stops itself.
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
