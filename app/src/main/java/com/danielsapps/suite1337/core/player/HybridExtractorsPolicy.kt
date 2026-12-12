package com.danielsapps.suite1337.core.player

import java.util.Locale

internal object HybridExtractorsPolicy {
    enum class Mode {
        STANDARD_ONLY,
        SYNTH_FIRST,
        STANDARD_THEN_SYNTH
    }

    private val STANDARD_EXTENSIONS = setOf(
        "m4b", "mka", "mp3", "m4a", "mp4", "m4v", "aac", "opus", "ogg", "oga", "flac", "wav",
        "webm", "mkv", "mov", "3gp", "amr", "ac3", "eac3", "ts", "m3u8", "mpd", "ism", "alac", "wma"
    )

    fun extractExtension(rawUri: String, hint: String?): String {
        val cleanHint = hint?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        if (cleanHint.isNotEmpty()) return cleanHint
        val beforeQuery = rawUri.substringBefore('?').substringBefore('#')
        val lastSeg = beforeQuery.substringAfterLast('/')
        return if ('.' in lastSeg) lastSeg.substringAfterLast('.').lowercase(Locale.US) else ""
    }

    fun selectMode(extension: String?, contentType: String?): Mode {
        val ext = extension?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        if (ext.isNotEmpty()) {
            if (ext in STANDARD_EXTENSIONS) return Mode.STANDARD_ONLY
            if (com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge.isLikelySynthExtension(ext)) {
                return Mode.SYNTH_FIRST
            }
        }
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (mime.startsWith("video/") ||
            mime in setOf(
                "audio/mp4", "audio/m4a", "audio/mpeg", "audio/mp3", "audio/ogg", "audio/opus",
                "audio/flac", "audio/wav", "audio/x-wav", "audio/aac", "audio/x-matroska",
                "audio/matroska", "audio/webm", "audio/ac3", "audio/eac3", "audio/3gpp",
                "application/x-mpegurl", "application/vnd.apple.mpegurl", "application/dash+xml"
            )
        ) {
            return Mode.STANDARD_ONLY
        }
        return Mode.STANDARD_THEN_SYNTH
    }
}
