package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * All-files access (`MANAGE_EXTERNAL_STORAGE`) helpers. On Android 11-16 (API 30+) the FUSE layer
 * hides `.nomedia` directories from non-privileged apps, so discovery of those folders needs this
 * grant (or a SAF tree fallback).
 */
object AllFilesAccess {
    fun isGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /**
     * Pure decision used by the banner and unit tests: only prompt when Hidden Folders is enabled,
     * the device is API 30+, and the grant is still missing.
     */
    fun shouldPrompt(hiddenFoldersEnabled: Boolean, sdkInt: Int, isGranted: Boolean): Boolean =
        hiddenFoldersEnabled && sdkInt >= Build.VERSION_CODES.R && !isGranted

    fun appSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun globalSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Launches the per-app screen, then the global list; returns `false` when neither resolves (use SAF). */
    fun launchSettings(context: Context): Boolean {
        val intents = listOf(appSettingsIntent(context), globalSettingsIntent())
        for (intent in intents) {
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (started) return true
        }
        return false
    }
}
