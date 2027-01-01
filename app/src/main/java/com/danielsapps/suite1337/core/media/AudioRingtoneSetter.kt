package com.danielsapps.suite1337.core.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.net.toUri
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

enum class SystemRingtoneKind(
    val ringtoneManagerType: Int,
    val relativeDir: String
) {
    RINGTONE(RingtoneManager.TYPE_RINGTONE, Environment.DIRECTORY_RINGTONES),
    NOTIFICATION(RingtoneManager.TYPE_NOTIFICATION, Environment.DIRECTORY_NOTIFICATIONS),
    ALARM(RingtoneManager.TYPE_ALARM, Environment.DIRECTORY_ALARMS)
}

sealed interface RingtoneSetResult {
    data class Success(val uri: Uri, val kind: SystemRingtoneKind) : RingtoneSetResult
    data class NeedsWriteSettingsPermission(val settingsIntent: Intent) : RingtoneSetResult
    data class Error(val message: String) : RingtoneSetResult
}

/**
 * Sets any local or remote audio clip (`.mp3`, `.m4a`, `.ogg`, `.wav`, `.flac`, `.opus`, or synth
 * tracker/MIDI pre-rendered to `.m4a`) as Android's default Ringtone, Notification, or Alarm sound
 * via `MediaStore.Audio.Media` flags + `RingtoneManager.setActualDefaultRingtoneUri`.
 */
class AudioRingtoneSetter(
    private val context: Context,
    private val storage: ScopedMediaStorage
) {
    fun canWriteSystemSettings(): Boolean = Settings.System.canWrite(context)

    fun createWriteSettingsIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_WRITE_SETTINGS,
        "package:${context.packageName}".toUri()
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    suspend fun setAsDefault(
        sourceUri: Uri,
        displayNameHint: String?,
        kind: SystemRingtoneKind
    ): RingtoneSetResult = withContext(Dispatchers.IO) {
        if (!canWriteSystemSettings()) {
            return@withContext RingtoneSetResult.NeedsWriteSettingsPermission(createWriteSettingsIntent())
        }
        val rawName = displayNameHint?.takeIf { it.isNotBlank() } ?: storage.resolveDisplayName(sourceUri)
        val ext = storage.resolveExtension(sourceUri, "m4a").lowercase(Locale.US)
        val baseTitle = rawName.substringBeforeLast('.').ifBlank { "1337_sound" }
        val scratchIn = storage.copyUriToScratchFile(sourceUri, "rt_in", ext)
        var scratchConv: File? = null
        try {
            val nativeReady = ext in setOf("mp3", "m4a", "ogg", "wav", "flac")
            val payloadFile = if (nativeReady) {
                scratchIn
            } else {
                val outM4a = File(context.cacheDir, "rt_conv_${System.nanoTime()}.m4a")
                scratchConv = outM4a
                val args = arrayOf("-y", "-i", scratchIn.absolutePath, "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", outM4a.absolutePath)
                val session = FfmpegCancelableRunner.executeArguments(args)
                if (!ReturnCode.isSuccess(session.returnCode) || !outM4a.isFile || outM4a.length() == 0L) {
                    throw IOException("Could not convert clip to ringtone format.")
                }
                outM4a
            }
            val finalExt = payloadFile.extension.lowercase(Locale.US)
            val mime = when (finalExt) {
                "mp3" -> "audio/mpeg"
                "ogg" -> "audio/ogg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                else -> "audio/mp4"
            }
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "${baseTitle}_${kind.name.lowercase(Locale.US)}.$finalExt")
                put(MediaStore.Audio.Media.TITLE, baseTitle)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.IS_RINGTONE, if (kind == SystemRingtoneKind.RINGTONE) 1 else 0)
                put(MediaStore.Audio.Media.IS_NOTIFICATION, if (kind == SystemRingtoneKind.NOTIFICATION) 1 else 0)
                put(MediaStore.Audio.Media.IS_ALARM, if (kind == SystemRingtoneKind.ALARM) 1 else 0)
                put(MediaStore.Audio.Media.IS_MUSIC, 0)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${kind.relativeDir}/1337 Suite")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
            }
            val inserted = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to insert ringtone into MediaStore.")
            context.contentResolver.openOutputStream(inserted)?.use { out ->
                payloadFile.inputStream().use { inp -> inp.copyTo(out) }
            } ?: throw IOException("Failed to write ringtone stream.")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.update(
                    inserted,
                    ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                    null,
                    null
                )
            }
            RingtoneManager.setActualDefaultRingtoneUri(context, kind.ringtoneManagerType, inserted)
            RingtoneSetResult.Success(inserted, kind)
        } catch (t: Throwable) {
            RingtoneSetResult.Error(t.message ?: "Failed to assign system sound.")
        } finally {
            runCatching { scratchIn.delete() }
            scratchConv?.let { runCatching { it.delete() } }
        }
    }
}
