package com.danielsapps.suite1337.core.explorer.apk

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.danielsapps.suite1337.MainActivity
import java.io.File

/**
 * Persisted just before a self-update `session.commit(...)` / `ACTION_VIEW` launch so the freshly
 * installed build can detect the update it requested and reopen itself.
 */
data class SelfUpdateRestartMarker(
    val requestedAtMs: Long,
    val previousVersionCode: Long,
    val previousUpdateTimeMs: Long,
    val stagedApkPath: String?,
    val activeExplorerUri: String?
)

/** `filesDir/self_update_restart_marker.json` read/write (hand-rolled flat JSON; pure-JVM testable). */
object SelfUpdateRestartMarkerStore {
    const val FILE_NAME = "self_update_restart_marker.json"
    const val MAX_AGE_MS = 10L * 60L * 1000L

    fun fileIn(filesDir: File): File = File(filesDir, FILE_NAME)

    fun write(filesDir: File, marker: SelfUpdateRestartMarker): Boolean = runCatching {
        if (!filesDir.exists()) filesDir.mkdirs()
        val target = fileIn(filesDir)
        val tmp = File(filesDir, "$FILE_NAME.tmp")
        tmp.writeText(encode(marker), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun read(filesDir: File): SelfUpdateRestartMarker? = runCatching {
        val file = fileIn(filesDir)
        if (!file.isFile) null else decode(file.readText(Charsets.UTF_8))
    }.getOrNull()

    fun delete(filesDir: File) {
        runCatching { fileIn(filesDir).delete() }
        runCatching { File(filesDir, "$FILE_NAME.tmp").delete() }
    }

    internal fun encode(m: SelfUpdateRestartMarker): String = buildString {
        append("{\n")
        append("  \"requestedAtMs\": ").append(m.requestedAtMs).append(",\n")
        append("  \"previousVersionCode\": ").append(m.previousVersionCode).append(",\n")
        append("  \"previousUpdateTimeMs\": ").append(m.previousUpdateTimeMs).append(",\n")
        append("  \"stagedApkPath\": ").append(quote(m.stagedApkPath)).append(",\n")
        append("  \"activeExplorerUri\": ").append(quote(m.activeExplorerUri)).append("\n")
        append("}\n")
    }

    internal fun decode(json: String): SelfUpdateRestartMarker? {
        val requestedAt = longField(json, "requestedAtMs") ?: return null
        return SelfUpdateRestartMarker(
            requestedAtMs = requestedAt,
            previousVersionCode = longField(json, "previousVersionCode") ?: 0L,
            previousUpdateTimeMs = longField(json, "previousUpdateTimeMs") ?: 0L,
            stagedApkPath = stringField(json, "stagedApkPath"),
            activeExplorerUri = stringField(json, "activeExplorerUri")
        )
    }

    private fun longField(json: String, name: String): Long? =
        Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()

    private fun stringField(json: String, name: String): String? {
        val m = Regex("\"$name\"\\s*:\\s*(null|\"((?:[^\"\\\\]|\\\\.)*)\")").find(json) ?: return null
        if (m.groupValues[1] == "null") return null
        return unescape(m.groupValues[2])
    }

    private fun quote(value: String?): String {
        if (value == null) return "null"
        val sb = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun unescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c != '\\' || i + 1 >= raw.length) { sb.append(c); i++; continue }
            when (val n = raw[i + 1]) {
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> {
                    val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                    sb.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                    i += 4
                }
                else -> sb.append(n)
            }
            i += 2
        }
        return sb.toString()
    }
}

/** Android side effects for [SelfUpdateRelaunchHandler] (faked in pure-JVM tests). */
internal interface SelfUpdateRelaunchActions {
    /** Fires the `PendingIntent` + `startActivity` relaunch of `MainActivity`; returns whether a start call succeeded. */
    fun relaunchMainActivity(): Boolean

    /** Posts the auto-cancelling "1337 Suite updated - Tap to reopen" heads-up / full-screen notification. */
    fun postUpdatedNotification()
}

internal enum class SelfUpdateRelaunchOutcome { NO_MARKER, EXPIRED, RELAUNCHED }

/**
 * `MY_PACKAGE_REPLACED` handler: consumes a fresh `self_update_restart_marker.json` (age `< 10 min`),
 * removes the consumed staged APK from `apk_install_staging/`, relaunches `MainActivity`, and always
 * leaves the tap-to-reopen notification as the OEM background-activity-launch fallback.
 */
internal class SelfUpdateRelaunchHandler(
    private val filesDir: File,
    private val actions: SelfUpdateRelaunchActions,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    fun onMyPackageReplaced(): SelfUpdateRelaunchOutcome {
        val marker = SelfUpdateRestartMarkerStore.read(filesDir)
        if (marker == null) {
            // Corrupt/unreadable marker files are removed too so they cannot trigger a later relaunch.
            SelfUpdateRestartMarkerStore.delete(filesDir)
            return SelfUpdateRelaunchOutcome.NO_MARKER
        }
        SelfUpdateRestartMarkerStore.delete(filesDir)
        val ageMs = clockMs() - marker.requestedAtMs
        if (ageMs < 0L || ageMs >= SelfUpdateRestartMarkerStore.MAX_AGE_MS) return SelfUpdateRelaunchOutcome.EXPIRED
        deleteConsumedStagedApk(marker.stagedApkPath)
        runCatching { actions.relaunchMainActivity() }
        runCatching { actions.postUpdatedNotification() }
        return SelfUpdateRelaunchOutcome.RELAUNCHED
    }

    private fun deleteConsumedStagedApk(path: String?) {
        if (path.isNullOrBlank()) return
        val file = File(path)
        // Only ever delete inside an apk_install_staging/ directory.
        if (file.parentFile?.name != ApkStagingCachePolicy.STAGING_DIR_NAME) return
        val dir = file.parentFile ?: return
        runCatching { file.delete() }
        runCatching { ApkStagingCachePolicy.sidecarFileFor(dir, file.name).delete() }
    }
}

object SelfUpdateRestart {
    const val EXTRA_RESTARTED = "extra_self_update_restarted"
    private const val RELAUNCH_REQUEST_CODE = 0x1337B1

    fun buildRelaunchIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_RESTARTED, true)

    internal fun androidActions(context: Context): SelfUpdateRelaunchActions = object : SelfUpdateRelaunchActions {
        override fun relaunchMainActivity(): Boolean {
            val relaunch = buildRelaunchIntent(context)
            val options = ApkInstallAlerts.backgroundLaunchOptions()
            runCatching {
                PendingIntent.getActivity(
                    context, RELAUNCH_REQUEST_CODE, relaunch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, options
                ).send(context, 0, null, null, null, null, options)
            }
            return runCatching { context.startActivity(relaunch, options) }.isSuccess
        }

        override fun postUpdatedNotification() =
            ApkInstallAlerts.postSelfUpdated(context, buildRelaunchIntent(context))
    }
}

/** Registered `android:exported="false"` for `android.intent.action.MY_PACKAGE_REPLACED`. */
class SelfUpdateReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appContext = context.applicationContext
        SelfUpdateRelaunchHandler(appContext.filesDir, SelfUpdateRestart.androidActions(appContext))
            .onMyPackageReplaced()
    }
}
