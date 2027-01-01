package com.danielsapps.suite1337.core.backup.telephony.role

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/**
 * Disabled-by-default `WAP_PUSH_DELIVER` receiver required strictly for `RoleManager.ROLE_SMS`
 * eligibility during temporary restore/backup/delete windows.
 */
class WapPushMmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        IncomingSmsRoleBuffer.recordIncomingMmsNotification()
    }
}
