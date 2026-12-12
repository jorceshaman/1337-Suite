package com.danielsapps.suite1337.core.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

data class MappedMediaError(
    val reason: String,
    val technicalDetails: String?,
    val reasonUiText: UiText = UiText.DynamicString(reason)
)

class ZeroByteMediaException(fileName: String) :
    IOException("File '$fileName' is empty (0 bytes) and contains no recoverable media data.")

class FfmpegExecutionException(
    val returnCode: Int,
    val lastErrorLine: String?,
    val fullLogTail: String
) : IOException(
    buildString {
        append("FFmpeg exited with code $returnCode")
        if (!lastErrorLine.isNullOrBlank()) {
            append(": $lastErrorLine")
        }
    }
)

object MediaErrorMapper {

    @JvmOverloads
    @OptIn(UnstableApi::class)
    fun map(throwable: Throwable, context: Context? = null): MappedMediaError {
        val mapped = mapInternal(throwable)
        return if (context != null) {
            mapped.copy(reason = mapped.reasonUiText.asString(context))
        } else {
            mapped
        }
    }

    @OptIn(UnstableApi::class)
    private fun mapInternal(throwable: Throwable): MappedMediaError {
        val rawCause = unwrap(throwable)
        val combinedMessage = buildString {
            append(throwable.message.orEmpty())
            if (rawCause !== throwable && !rawCause.message.isNullOrBlank()) {
                append(" | ")
                append(rawCause.message)
            }
        }
        val lower = combinedMessage.lowercase(Locale.US)

        return when {
            rawCause is ZeroByteMediaException || throwable is ZeroByteMediaException -> MappedMediaError(
                reason = "This file is empty (0 bytes) and contains no usable video, audio, or image data.",
                technicalDetails = formatDetails(throwable),
                reasonUiText = UiText.StringResource(R.string.media_err_empty)
            )

            rawCause is OutOfMemoryError || throwable is OutOfMemoryError -> MappedMediaError(
                reason = "This photo or video is too large for available memory. Try a smaller size, shorter clip, or lower resolution.",
                technicalDetails = formatDetails(throwable),
                reasonUiText = UiText.StringResource(R.string.media_err_oom)
            )

            rawCause is SecurityException || throwable is SecurityException -> MappedMediaError(
                reason = "Permission to read that file expired, or the file was moved. Select the file again and retry.",
                technicalDetails = formatDetails(throwable),
                reasonUiText = UiText.StringResource(R.string.media_err_permission)
            )

            rawCause is FileNotFoundException || throwable is FileNotFoundException -> MappedMediaError(
                reason = "That file was moved, renamed, or deleted. Select it again from your gallery or folder.",
                technicalDetails = formatDetails(throwable),
                reasonUiText = UiText.StringResource(R.string.media_err_not_found)
            )

            lower.contains("enospc") ||
                lower.contains("no space left") ||
                lower.contains("disk full") ||
                lower.contains("not enough space") -> MappedMediaError(
                reason = "Your device is low on storage space. Free up space and try saving again.",
                technicalDetails = formatDetails(throwable),
                reasonUiText = UiText.StringResource(R.string.media_err_disk_full)
            )

            throwable is FfmpegExecutionException -> mapFfmpegException(throwable)
            rawCause is FfmpegExecutionException -> mapFfmpegException(rawCause)

            throwable is ExportException -> mapExportException(throwable)
            rawCause is ExportException -> mapExportException(rawCause)

            throwable is PlaybackException -> mapPlaybackException(throwable)
            rawCause is PlaybackException -> mapPlaybackException(rawCause)

            rawCause is UnsupportedOperationException || throwable is UnsupportedOperationException -> {
                val ui = throwable.message?.takeIf { it.isNotBlank() }
                    ?.let { UiText.DynamicString(it) }
                    ?: UiText.StringResource(R.string.media_err_unsupported)
                MappedMediaError(
                    reason = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "This format, codec, or edit option is not supported for this file.",
                    technicalDetails = formatDetails(throwable),
                    reasonUiText = ui
                )
            }

            rawCause is IllegalArgumentException || throwable is IllegalArgumentException -> {
                val ui = throwable.message?.takeIf { it.isNotBlank() }
                    ?.let { UiText.DynamicString(it) }
                    ?: UiText.StringResource(R.string.media_err_invalid_input)
                MappedMediaError(
                    reason = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Check your selected file and export options, then try again.",
                    technicalDetails = formatDetails(throwable),
                    reasonUiText = ui
                )
            }

            rawCause is IOException || throwable is IOException -> {
                val (reason, ui) = when {
                    lower.contains("decode") || lower.contains("corrupt") || lower.contains("invalid") ->
                        "Parts of this file appear damaged or unreadable. Try Repair Corrupted Media to rescue it." to
                            UiText.StringResource(R.string.media_err_corrupt_stream)
                    lower.contains("permission") || lower.contains("denied") ->
                        "Permission to read that file expired, or the file was moved. Select the file again and retry." to
                            UiText.StringResource(R.string.media_err_permission)
                    else ->
                        "Could not read the source file or save the exported file to storage." to
                            UiText.StringResource(R.string.media_err_io)
                }
                MappedMediaError(
                    reason = reason,
                    technicalDetails = formatDetails(throwable),
                    reasonUiText = ui
                )
            }

            else -> {
                val msg = throwable.message?.takeIf { it.isNotBlank() && it.length <= 120 }
                MappedMediaError(
                    reason = msg ?: "Something went wrong while processing this media file.",
                    technicalDetails = formatDetails(throwable),
                    reasonUiText = msg?.let { UiText.DynamicString(it) }
                        ?: UiText.StringResource(R.string.media_err_unexpected)
                )
            }
        }
    }

    private fun mapFfmpegException(ex: FfmpegExecutionException): MappedMediaError {
        val lastLine = ex.lastErrorLine.orEmpty()
        val combined = "${lastLine}\n${ex.fullLogTail}".lowercase(Locale.US)

        val (reason, ui) = when {
            combined.contains("no space left") || combined.contains("enospc") ->
                "Your device is low on storage space. Free up space and try saving again." to
                    UiText.StringResource(R.string.media_err_disk_full)
            combined.contains("permission denied") ->
                "Permission to read that file expired, or the file was moved. Select the file again and retry." to
                    UiText.StringResource(R.string.media_err_permission)
            combined.contains("no such file") ->
                "That file was moved, renamed, or deleted. Select it again from your gallery or folder." to
                    UiText.StringResource(R.string.media_err_not_found)
            combined.contains("invalid data found") ||
                combined.contains("moov atom not found") ||
                combined.contains("corrupt") ||
                combined.contains("end of file") ->
                "Parts of this file appear damaged or unreadable. Try Repair Corrupted Media to rescue it." to
                    UiText.StringResource(R.string.media_err_corrupt_stream)
            combined.contains("unknown encoder") ||
                combined.contains("unknown decoder") ||
                combined.contains("unsupported codec") ||
                combined.contains("could not find codec") ||
                combined.contains("not supported in") ->
                "This format, codec, or edit option is not supported for this file." to
                    UiText.StringResource(R.string.media_err_unsupported)
            combined.contains("does not contain any stream") ||
                combined.contains("matches no streams") ->
                "A selected video, audio, or subtitle track could not be found in this file." to
                    UiText.StringResource(R.string.media_err_ffmpeg_missing_stream)
            combined.contains("out of memory") || combined.contains("cannot allocate memory") ->
                "This photo or video is too large for available memory. Try a smaller size, shorter clip, or lower resolution." to
                    UiText.StringResource(R.string.media_err_oom)
            lastLine.isNotBlank() ->
                "Export failed: ${lastLine.take(110)}" to
                    UiText.StringResource(R.string.media_err_ffmpeg_detail, lastLine.take(110))
            else ->
                "Export failed while processing this file (code ${ex.returnCode})." to
                    UiText.StringResource(R.string.media_err_ffmpeg_exit_code, ex.returnCode)
        }

        val details = buildString {
            appendLine("FFmpeg exit code: ${ex.returnCode}")
            if (lastLine.isNotBlank()) {
                appendLine("Error: $lastLine")
            }
            if (ex.fullLogTail.isNotBlank()) {
                appendLine()
                append(ex.fullLogTail)
            }
        }.trim()

        return MappedMediaError(reason = reason, technicalDetails = details, reasonUiText = ui)
    }

    @OptIn(UnstableApi::class)
    private fun mapExportException(ex: ExportException): MappedMediaError {
        val codeName = ex.errorCodeName
        val (reason, ui) = when (ex.errorCode) {
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "That file was moved, renamed, or deleted. Select it again from your gallery or folder." to
                    UiText.StringResource(R.string.media_err_not_found)
            ExportException.ERROR_CODE_IO_NO_PERMISSION ->
                "Permission to read that file expired, or the file was moved. Select the file again and retry." to
                    UiText.StringResource(R.string.media_err_permission)
            ExportException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            ExportException.ERROR_CODE_IO_UNSPECIFIED ->
                "Could not read the source file or save the exported file to storage." to
                    UiText.StringResource(R.string.media_err_io)
            ExportException.ERROR_CODE_DECODER_INIT_FAILED,
            ExportException.ERROR_CODE_DECODING_FAILED,
            ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Parts of this file appear damaged or unreadable. Try Repair Corrupted Media to rescue it." to
                    UiText.StringResource(R.string.media_err_corrupt_stream)
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
            ExportException.ERROR_CODE_ENCODING_FAILED,
            ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED ->
                "Your device's hardware video chip could not encode this resolution or format. Try another codec or lower resolution." to
                    UiText.StringResource(R.string.media_err_hw_encoder)
            ExportException.ERROR_CODE_MUXING_FAILED,
            ExportException.ERROR_CODE_MUXING_TIMEOUT ->
                "This file format does not accept one of the selected video, audio, or subtitle tracks." to
                    UiText.StringResource(R.string.media_err_muxer)
            ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
            ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED ->
                "Could not finish applying one of the active video or audio effects." to
                    UiText.StringResource(R.string.media_err_effects)
            else ->
                "Fast hardware export failed ($codeName). Try another codec or switch format to MKV." to
                    UiText.StringResource(R.string.media_err_media3_generic, codeName)
        }
        return MappedMediaError(
            reason = reason,
            technicalDetails = "Media3 ExportException [$codeName / ${ex.errorCode}]\n${formatDetails(ex)}",
            reasonUiText = ui
        )
    }

    private fun mapPlaybackException(ex: PlaybackException): MappedMediaError {
        val codeName = ex.errorCodeName
        val (reason, ui) = when (ex.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "That file was moved, renamed, or deleted. Select it again from your gallery or folder." to
                    UiText.StringResource(R.string.media_err_not_found)
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
                "Permission to read that file expired, or the file was moved. Select the file again and retry." to
                    UiText.StringResource(R.string.media_err_permission)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                "Parts of this file appear damaged or unreadable. Try Repair Corrupted Media to rescue it." to
                    UiText.StringResource(R.string.media_err_corrupt_stream)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                "This file format cannot be played by the default player on this device." to
                    UiText.StringResource(R.string.media_err_container_unsupported)
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                "This format, codec, or edit option is not supported for this file." to
                    UiText.StringResource(R.string.media_err_unsupported)
            else ->
                "Playback could not start ($codeName)." to
                    UiText.StringResource(R.string.media_err_playback_generic, codeName)
        }
        return MappedMediaError(
            reason = reason,
            technicalDetails = "PlaybackException [$codeName / ${ex.errorCode}]\n${formatDetails(ex)}",
            reasonUiText = ui
        )
    }

    @OptIn(UnstableApi::class)
    private fun unwrap(throwable: Throwable): Throwable {
        var current = throwable
        var depth = 0
        while (current.cause != null && current.cause !== current && depth < 6) {
            if (current is FfmpegExecutionException ||
                current is ExportException ||
                current is PlaybackException ||
                current is OutOfMemoryError ||
                current is SecurityException ||
                current is FileNotFoundException
            ) {
                return current
            }
            current = current.cause!!
            depth++
        }
        return current
    }

    private fun formatDetails(throwable: Throwable): String = buildString {
        append(throwable.javaClass.name)
        throwable.message?.takeIf { it.isNotBlank() }?.let {
            append(": ")
            append(it)
        }
        val cause = throwable.cause
        if (cause != null && cause !== throwable) {
            append("\nCaused by: ")
            append(cause.javaClass.name)
            cause.message?.takeIf { it.isNotBlank() }?.let {
                append(": ")
                append(it)
            }
        }
    }
}
