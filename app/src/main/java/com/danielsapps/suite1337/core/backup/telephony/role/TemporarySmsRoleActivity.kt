package com.danielsapps.suite1337.core.backup.telephony.role

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.danielsapps.suite1337.MainActivity

/**
 * Disabled-by-default `sms:` / `smsto:` / `mms:` / `mmsto:` activity required strictly for
 * `RoleManager.ROLE_SMS` eligibility during temporary restore/backup/delete windows.
 */
class TemporarySmsRoleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_MAIN) {
            runCatching {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        finish()
    }
}
