package com.danielsapps.suite1337.core.media

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import java.io.File

/**
 * Offline tracker/MIDI-to-WAV pre-renderer using `LibVLC` `--sout` so keygen tracker modules
 * (`.xm`, `.it`, `.s3m`, `.mod`, etc.) and MIDI files (`.mid`, `.midi`, with optional `.sf2`
 * SoundFont) can be edited, leveled, and noise-cleaned via `FFmpegKit` in `MediaStudioScreen`.
 */
object LibVlcAudioRenderer {

    suspend fun renderToWav(
        context: Context,
        inputFile: File,
        outputWavFile: File,
        soundFontPath: String? = null,
        timeoutMs: Long = 120_000L
    ): Boolean = withContext(Dispatchers.IO) {
        val nativeSynthOk = runCatching {
            com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge.renderFileToWav(
                context = context,
                inputFile = inputFile,
                outputWavFile = outputWavFile,
                soundFontPath = soundFontPath
            )
        }.getOrDefault(false)
        if (nativeSynthOk && outputWavFile.exists() && outputWavFile.length() > 44L) {
            return@withContext true
        }

        val completion = CompletableDeferred<Boolean>()
        var libVlc: LibVLC? = null
        var player: VlcMediaPlayer? = null
        var media: Media? = null
        var finished = false
        var succeeded = false

        try {
            val escapedOut = outputWavFile.absolutePath.replace("'", "\\'")
            val soutArg = "#transcode{acodec=s16l,channels=2,samplerate=44100}:std{access=file,mux=wav,dst='$escapedOut'}"
            val options = arrayListOf(
                "--intf=dummy",
                "--no-video",
                "--sout=$soutArg",
                "--sout-keep"
            )
            if (!soundFontPath.isNullOrBlank() && File(soundFontPath).exists()) {
                options.add("--soundfont=$soundFontPath")
            }

            libVlc = LibVLC(context.applicationContext, options)
            player = VlcMediaPlayer(libVlc)
            media = Media(libVlc, inputFile.absolutePath)
            if (!soundFontPath.isNullOrBlank() && File(soundFontPath).exists()) {
                media.addOption(":soundfont=$soundFontPath")
            }

            player.setEventListener { event ->
                when (event.type) {
                    VlcMediaPlayer.Event.EndReached -> {
                        if (!completion.isCompleted) completion.complete(true)
                    }
                    VlcMediaPlayer.Event.EncounteredError -> {
                        if (!completion.isCompleted) completion.complete(false)
                    }
                }
            }

            player.media = media
            media.release()
            media = null
            player.play()

            finished = withTimeoutOrNull(timeoutMs) { completion.await() } == true
            succeeded = finished
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            succeeded = false
        } finally {
            runCatching { player?.setEventListener(null) }
            runCatching { player?.stop() }
            runCatching { player?.release() }
            runCatching { media?.release() }
            runCatching { libVlc?.release() }
            if (!succeeded) {
                runCatching { outputWavFile.delete() }
            }
        }
        // Check WAV output size only after LibVLC stops and flushes the RIFF header.
        val valid = succeeded && outputWavFile.exists() && outputWavFile.length() > 44L
        if (!valid) {
            runCatching { outputWavFile.delete() }
        }
        valid
    }

    fun requiresLibVlcPreRender(extension: String?, uri: Uri? = null): Boolean {
        val ext = extension?.takeIf { it.isNotBlank() }
            ?: uri?.lastPathSegment?.substringAfterLast('.', "")
        return MediaFormatRegistry.isTrackerExtension(ext) ||
            MediaFormatRegistry.isChiptuneExtension(ext) ||
            MediaFormatRegistry.isMidiExtension(ext)
    }
}
