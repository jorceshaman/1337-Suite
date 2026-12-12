package com.danielsapps.suite1337.core.cast

import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.conversion.engines.TimedTextAndPlaylistConverter
import com.danielsapps.suite1337.core.remote.dlna.ByteArrayRangeSource
import com.danielsapps.suite1337.core.remote.dlna.DlnaByteRangeSource
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-JVM subtitle reader and WebVTT converter for Chromecast & DLNA/UPnP CORS-served tracks.
 * Supports `.srt`, `.ass`/`.ssa`, `.lrc`, `.smil`, and `.vtt` (bounded at 2 MiB).
 */
object CastSubtitleVttConverter {
    const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
    const val WEBVTT_MIME_TYPE = "text/vtt; charset=utf-8"

    fun convertToWebVttBytes(rawBytes: ByteArray, sourceExtension: String): ByteArray {
        val ext = sourceExtension.trim().trimStart('.').lowercase(Locale.US)
        val rawText = String(rawBytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
        val vtt = if (ext == "vtt" && rawText.trimStart().startsWith("WEBVTT", ignoreCase = true)) {
            rawText
        } else {
            TimedTextAndPlaylistConverter.convertTimedText(
                raw = rawText,
                sourceExt = ext.ifBlank { "srt" },
                targetId = FormatConversionRegistry.SUB_VTT,
                options = ConversionOptions()
            )
        }
        return vtt.toByteArray(StandardCharsets.UTF_8)
    }

    fun convertRangeSourceToWebVtt(
        source: DlnaByteRangeSource,
        sourceExtension: String
    ): ByteArrayRangeSource? {
        val (stream, extraClose) = runCatching { source.openRange(0L, null) }.getOrNull() ?: return null
        val bytes = try {
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (total < MAX_SUBTITLE_BYTES) {
                    val read = input.read(buf, 0, minOf(buf.size, MAX_SUBTITLE_BYTES - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            }
        } finally {
            runCatching { extraClose?.close() }
        }
        if (bytes.isEmpty()) return null
        val vttBytes = runCatching { convertToWebVttBytes(bytes, sourceExtension) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val stem = source.displayFileName.substringBeforeLast('.').ifBlank { "subtitle" }
        return ByteArrayRangeSource(
            bytes = vttBytes,
            contentType = WEBVTT_MIME_TYPE,
            displayFileName = "$stem.vtt"
        )
    }
}
