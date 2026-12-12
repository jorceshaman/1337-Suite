package com.danielsapps.suite1337.core.media

import java.util.Locale

enum class MediaFamily(val label: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    TRACKER("Keygen Tracker"),
    MIDI("MIDI"),
    IMAGE("Photo")
}

enum class ImageCategory {
    NONE,
    STANDARD,
    ANIMATED,
    VECTOR,
    RAW,
    EXOTIC
}

enum class PlaybackRoute {
    MEDIA3_PRIMARY,
    MEDIA3_SYNTH_PCM,
    LIBVLC_PRIMARY,
    LIBVLC_MODPLUG,
    ANDROID_MIDI_PLAYER,
    IMAGE_VIEWER
}

data class MediaFormatSpec(
    val extension: String,
    val canonicalMime: String,
    val family: MediaFamily,
    val imageCategory: ImageCategory = ImageCategory.NONE,
    val badgeLabel: String? = null,
    val playbackRoute: PlaybackRoute,
    val oftenSkippedByMediaStore: Boolean = false,
    val aliasMimes: Set<String> = emptySet()
) {
    val isVideo: Boolean get() = family == MediaFamily.VIDEO
    val isImage: Boolean get() = family == MediaFamily.IMAGE
    val isAudioLike: Boolean get() = family == MediaFamily.AUDIO || family == MediaFamily.TRACKER || family == MediaFamily.MIDI
    val isTrackerOrMidi: Boolean get() = family == MediaFamily.TRACKER || family == MediaFamily.MIDI
    val isRaw: Boolean get() = imageCategory == ImageCategory.RAW
    val isRawOrExotic: Boolean get() = imageCategory == ImageCategory.RAW ||
        imageCategory == ImageCategory.EXOTIC ||
        imageCategory == ImageCategory.VECTOR
}

/**
 * Canonical registry for all supported Video, Audio, Keygen Tracker, MIDI, Photo, Vector,
 * and Camera RAW extensions across `MediaStoreRepository`, `FolderMediaClassifier`,
 * `IncomingShareRouter`, `HybridMediaPlayer`, and Media Studio screens.
 */
object MediaFormatRegistry {

    private fun video(
        ext: String,
        mime: String,
        badge: String? = null,
        route: PlaybackRoute = PlaybackRoute.MEDIA3_PRIMARY,
        skippedByMediaStore: Boolean = false,
        aliases: Set<String> = emptySet()
    ) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.VIDEO,
        badgeLabel = badge,
        playbackRoute = route,
        oftenSkippedByMediaStore = skippedByMediaStore,
        aliasMimes = aliases
    )

    private fun audio(
        ext: String,
        mime: String,
        badge: String? = ext.uppercase(Locale.US),
        route: PlaybackRoute = PlaybackRoute.MEDIA3_PRIMARY,
        skippedByMediaStore: Boolean = false,
        aliases: Set<String> = emptySet()
    ) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.AUDIO,
        badgeLabel = badge,
        playbackRoute = route,
        oftenSkippedByMediaStore = skippedByMediaStore,
        aliasMimes = aliases
    )

    private fun tracker(ext: String, mime: String) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.TRACKER,
        badgeLabel = ext.uppercase(Locale.US),
        playbackRoute = PlaybackRoute.MEDIA3_SYNTH_PCM,
        oftenSkippedByMediaStore = true,
        aliasMimes = setOf("audio/x-mod", "audio/mod")
    )

    private fun chiptune(ext: String, mime: String) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.TRACKER,
        badgeLabel = ext.uppercase(Locale.US),
        playbackRoute = PlaybackRoute.MEDIA3_SYNTH_PCM,
        oftenSkippedByMediaStore = true
    )

    private fun midi(
        ext: String,
        mime: String,
        route: PlaybackRoute = PlaybackRoute.MEDIA3_SYNTH_PCM,
        aliases: Set<String> = emptySet()
    ) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.MIDI,
        badgeLabel = ext.uppercase(Locale.US),
        playbackRoute = route,
        oftenSkippedByMediaStore = true,
        aliasMimes = aliases
    )

    private fun image(
        ext: String,
        mime: String,
        category: ImageCategory,
        badge: String? = null,
        skippedByMediaStore: Boolean = false,
        aliases: Set<String> = emptySet()
    ) = MediaFormatSpec(
        extension = ext,
        canonicalMime = mime,
        family = MediaFamily.IMAGE,
        imageCategory = category,
        badgeLabel = badge,
        playbackRoute = PlaybackRoute.IMAGE_VIEWER,
        oftenSkippedByMediaStore = skippedByMediaStore,
        aliasMimes = aliases
    )

    val ALL_SPECS: List<MediaFormatSpec> = listOf(
        // ---- Video (20) ----
        video("mp4", "video/mp4", badge = null, route = PlaybackRoute.MEDIA3_PRIMARY),
        video("m4v", "video/x-m4v", badge = null, route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("video/mp4")),
        video("mkv", "video/x-matroska", badge = "MKV", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        video("webm", "video/webm", badge = "WEBM", route = PlaybackRoute.MEDIA3_PRIMARY),
        video("mov", "video/quicktime", badge = "MOV", route = PlaybackRoute.MEDIA3_PRIMARY),
        video("apv", "video/apv", badge = "APV", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        video("avi", "video/x-msvideo", badge = "AVI", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("video/avi")),
        video("ts", "video/mp2t", badge = "TS", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        video("m2ts", "video/mp2t", badge = "M2TS", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        video("mts", "video/mp2t", badge = "MTS", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        video("vob", "video/mpeg", badge = "VOB", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("video/x-ms-vob")),
        video("flv", "video/x-flv", badge = "FLV", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        video("wmv", "video/x-ms-wmv", badge = "WMV", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        video("asf", "video/x-ms-asf", badge = "ASF", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        video("3gp", "video/3gpp", badge = "3GP", route = PlaybackRoute.MEDIA3_PRIMARY),
        video("3g2", "video/3gpp2", badge = "3G2", route = PlaybackRoute.MEDIA3_PRIMARY),
        video("ogv", "video/ogg", badge = "OGV", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        video("mxf", "application/mxf", badge = "MXF", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("video/mxf")),
        video("rmvb", "application/vnd.rn-realmedia-vbr", badge = "RMVB", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("video/vnd.rn-realvideo")),
        video("divx", "video/divx", badge = "DIVX", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("video/x-divx")),

        // ---- Audio (23) ----
        audio("mp3", "audio/mpeg", badge = "MP3", route = PlaybackRoute.MEDIA3_PRIMARY),
        audio("m4a", "audio/mp4", badge = "M4A", route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("audio/x-m4a")),
        audio("m4b", "audio/mp4", badge = "M4B", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/m4b", "audio/x-m4b")),
        audio("aac", "audio/aac", badge = "AAC", route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("audio/aac-adts")),
        audio("flac", "audio/flac", badge = "FLAC", route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("audio/x-flac")),
        audio("opus", "audio/opus", badge = "OPUS", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/ogg")),
        audio("ogg", "audio/ogg", badge = "OGG", route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("application/ogg")),
        audio("oga", "audio/ogg", badge = "OGA", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        audio("wav", "audio/wav", badge = "WAV", route = PlaybackRoute.MEDIA3_PRIMARY, aliases = setOf("audio/x-wav", "audio/vnd.wave")),
        audio("wma", "audio/x-ms-wma", badge = "WMA", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        audio("alac", "audio/alac", badge = "ALAC", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true),
        audio("aiff", "audio/aiff", badge = "AIFF", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/x-aiff")),
        audio("aif", "audio/aiff", badge = "AIF", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/x-aiff")),
        audio("ac3", "audio/ac3", badge = "AC3", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        audio("eac3", "audio/eac3", badge = "EAC3", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/eac3-joc")),
        audio("dts", "audio/vnd.dts", badge = "DTS", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/dts")),
        audio("dtshd", "audio/vnd.dts.hd", badge = "DTS-HD", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/dts-hd")),
        audio("truehd", "audio/true-hd", badge = "TRUEHD", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/mlp")),
        audio("thd", "audio/true-hd", badge = "TRUEHD", route = PlaybackRoute.LIBVLC_PRIMARY, skippedByMediaStore = true, aliases = setOf("audio/mlp")),
        audio("amr", "audio/amr", badge = "AMR", route = PlaybackRoute.MEDIA3_PRIMARY),
        audio("awb", "audio/amr-wb", badge = "AWB", route = PlaybackRoute.MEDIA3_PRIMARY),
        audio("mka", "audio/x-matroska", badge = "MKA", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),
        audio("weba", "audio/webm", badge = "WEBA", route = PlaybackRoute.MEDIA3_PRIMARY, skippedByMediaStore = true),

        // ---- Keygen Trackers (11) ----
        tracker("xm", "audio/x-xm"),
        tracker("it", "audio/x-it"),
        tracker("s3m", "audio/x-s3m"),
        tracker("mod", "audio/x-mod"),
        tracker("mptm", "audio/x-mptm"),
        tracker("med", "audio/x-med"),
        tracker("669", "audio/x-669"),
        tracker("mtm", "audio/x-mtm"),
        tracker("okt", "audio/x-okt"),
        tracker("far", "audio/x-far"),
        tracker("umx", "audio/x-umx"),

        // ---- Chiptune / Game Music Emu (10) ----
        chiptune("spc", "audio/x-spc"),
        chiptune("nsf", "audio/x-nsf"),
        chiptune("nsfe", "audio/x-nsfe"),
        chiptune("vgm", "audio/x-vgm"),
        chiptune("vgz", "audio/x-vgz"),
        chiptune("gbs", "audio/x-gbs"),
        chiptune("hes", "audio/x-hes"),
        chiptune("ay", "audio/x-ay"),
        chiptune("kss", "audio/x-kss"),
        chiptune("sap", "audio/x-sap"),

        // ---- MIDI (6) ----
        midi("mid", "audio/midi", aliases = setOf("audio/x-midi", "audio/sp-midi")),
        midi("midi", "audio/midi", aliases = setOf("audio/x-midi")),
        midi("kar", "audio/midi", aliases = setOf("audio/karaoke", "audio/x-midi")),
        midi("xmf", "audio/xmf", route = PlaybackRoute.ANDROID_MIDI_PLAYER, aliases = setOf("audio/mobile-xmf")),
        midi("mxmf", "audio/mobile-xmf", route = PlaybackRoute.ANDROID_MIDI_PLAYER),
        midi("rtttl", "audio/x-rtttl", route = PlaybackRoute.ANDROID_MIDI_PLAYER, aliases = setOf("text/x-rtttl")),

        // ---- Photo, Animated, Vector & Exotic (28) ----
        image("jpg", "image/jpeg", ImageCategory.STANDARD, badge = null),
        image("jpeg", "image/jpeg", ImageCategory.STANDARD, badge = null),
        image("jpe", "image/jpeg", ImageCategory.STANDARD, badge = null),
        image("jfif", "image/jpeg", ImageCategory.STANDARD, badge = null),
        image("png", "image/png", ImageCategory.STANDARD, badge = null),
        image("apng", "image/apng", ImageCategory.ANIMATED, badge = "APNG", skippedByMediaStore = true),
        image("webp", "image/webp", ImageCategory.STANDARD, badge = null),
        image("gif", "image/gif", ImageCategory.ANIMATED, badge = "GIF"),
        image("bmp", "image/bmp", ImageCategory.STANDARD, badge = null, aliases = setOf("image/x-ms-bmp")),
        image("dib", "image/bmp", ImageCategory.STANDARD, badge = "BMP", skippedByMediaStore = true),
        image("heic", "image/heic", ImageCategory.EXOTIC, badge = "HEIC"),
        image("heif", "image/heif", ImageCategory.EXOTIC, badge = "HEIC"),
        image("avci", "image/avci", ImageCategory.EXOTIC, badge = "AVCI", skippedByMediaStore = true),
        image("avif", "image/avif", ImageCategory.EXOTIC, badge = "AVIF"),
        image("jxl", "image/jxl", ImageCategory.EXOTIC, badge = "JXL", skippedByMediaStore = true),
        image("jp2", "image/jp2", ImageCategory.EXOTIC, badge = "JP2", skippedByMediaStore = true),
        image("j2k", "image/j2k", ImageCategory.EXOTIC, badge = "J2K", skippedByMediaStore = true, aliases = setOf("image/jp2")),
        image("j2c", "image/j2c", ImageCategory.EXOTIC, badge = "J2C", skippedByMediaStore = true),
        image("tif", "image/tiff", ImageCategory.EXOTIC, badge = "TIFF", skippedByMediaStore = true),
        image("tiff", "image/tiff", ImageCategory.EXOTIC, badge = "TIFF", skippedByMediaStore = true),
        image("psd", "image/vnd.adobe.photoshop", ImageCategory.EXOTIC, badge = "PSD", skippedByMediaStore = true, aliases = setOf("application/x-photoshop")),
        image("qoi", "image/qoi", ImageCategory.EXOTIC, badge = "QOI", skippedByMediaStore = true),
        image("svg", "image/svg+xml", ImageCategory.VECTOR, badge = "SVG", skippedByMediaStore = true),
        image("svgz", "image/svg+xml", ImageCategory.VECTOR, badge = "SVG", skippedByMediaStore = true),
        image("tga", "image/x-tga", ImageCategory.EXOTIC, badge = "TGA", skippedByMediaStore = true, aliases = setOf("image/tga")),
        image("ico", "image/x-icon", ImageCategory.STANDARD, badge = null, aliases = setOf("image/vnd.microsoft.icon")),
        image("cur", "image/x-win-bitmap", ImageCategory.EXOTIC, badge = "CUR", skippedByMediaStore = true),
        image("wbmp", "image/vnd.wap.wbmp", ImageCategory.EXOTIC, badge = "WBMP", skippedByMediaStore = true),

        // ---- Camera RAW (20) ----
        image("dng", "image/x-adobe-dng", ImageCategory.RAW, badge = "DNG", skippedByMediaStore = true),
        image("cr2", "image/x-canon-cr2", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("cr3", "image/x-canon-cr3", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("nef", "image/x-nikon-nef", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("nrw", "image/x-nikon-nrw", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("arw", "image/x-sony-arw", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("srf", "image/x-sony-srf", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("sr2", "image/x-sony-sr2", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("orf", "image/x-olympus-orf", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("rw2", "image/x-panasonic-rw2", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("raf", "image/x-fuji-raf", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("pef", "image/x-pentax-pef", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("srw", "image/x-samsung-srw", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("3fr", "image/x-hasselblad-3fr", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("erf", "image/x-epson-erf", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("kdc", "image/x-kodak-kdc", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("dcr", "image/x-kodak-dcr", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("mrw", "image/x-minolta-mrw", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("x3f", "image/x-sigma-x3f", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true),
        image("raw", "image/x-raw", ImageCategory.RAW, badge = "RAW", skippedByMediaStore = true)
    )

    private val byExtension: Map<String, MediaFormatSpec> = ALL_SPECS.associateBy { it.extension }

    private val byMime: Map<String, MediaFormatSpec> = buildMap {
        // Prefer canonical primary specs first
        ALL_SPECS.forEach { spec ->
            putIfAbsent(spec.canonicalMime.lowercase(Locale.US), spec)
        }
        ALL_SPECS.forEach { spec ->
            spec.aliasMimes.forEach { alias ->
                putIfAbsent(alias.lowercase(Locale.US), spec)
            }
        }
    }

    val VIDEO_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.family == MediaFamily.VIDEO }.mapTo(LinkedHashSet()) { it.extension }
    val AUDIO_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.family == MediaFamily.AUDIO }.mapTo(LinkedHashSet()) { it.extension }
    val TRACKER_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.family == MediaFamily.TRACKER }.mapTo(LinkedHashSet()) { it.extension }
    val MIDI_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.family == MediaFamily.MIDI }.mapTo(LinkedHashSet()) { it.extension }
    val ALL_AUDIO_LIKE_EXTENSIONS: Set<String> = AUDIO_EXTENSIONS + TRACKER_EXTENSIONS + MIDI_EXTENSIONS
    val IMAGE_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.family == MediaFamily.IMAGE }.mapTo(LinkedHashSet()) { it.extension }
    val RAW_EXTENSIONS: Set<String> = ALL_SPECS.filter { it.imageCategory == ImageCategory.RAW }.mapTo(LinkedHashSet()) { it.extension }
    val EXOTIC_IMAGE_EXTENSIONS: Set<String> = ALL_SPECS.filter {
        it.imageCategory == ImageCategory.EXOTIC || it.imageCategory == ImageCategory.VECTOR
    }.mapTo(LinkedHashSet()) { it.extension }
    val ALL_SUPPORTED_EXTENSIONS: Set<String> = byExtension.keys

    /** Video MIME/codec substrings that require LibVLC decoding over stock ExoPlayer. */
    val LIBVLC_PREFERRED_VIDEO_CODEC_HINTS: List<String> = listOf(
        "mpeg2", "mp2v", "vc1", "vc-1", "wvc1", "wmv", "theora", "x-msvideo", "divx", "rv40", "realvideo"
    )

    /** Audio MIME/codec substrings that always prefer LibVLC decoding over stock ExoPlayer. */
    val LIBVLC_PREFERRED_AUDIO_CODEC_HINTS: List<String> = listOf(
        "dts", "truehd", "true-hd", "mlp", "wma", "alac", "aiff"
    )

    val CHIPTUNE_EXTENSIONS: Set<String> = setOf("spc", "nsf", "nsfe", "vgm", "vgz", "gbs", "hes", "ay", "kss", "sap")

    /** Audio codecs supported by Media3 only when a device MediaCodec decoder is present. */
    val DEVICE_DEPENDENT_MEDIA3_AUDIO_HINTS: List<String> = listOf(
        "ac3", "ac-3", "eac3", "ec-3"
    )

    /** Subtitle MIME/codec substrings that prefer LibVLC rendering (SSA/ASS, PGS, VobSub). */
    val LIBVLC_PREFERRED_SUBTITLE_HINTS: List<String> = listOf(
        "ass", "ssa", "pgs", "hdmv", "dvd", "vobsub"
    )

    /** Subtitle extensions supported for sidecar import, muxing, and burn-in. */
    val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "vtt", "ass", "ssa", "sub")

    /** DRM-free Kindle / PalmDOC ebook extensions handled by `KindleUnpackerEngine` (kept out of [ALL_SPECS] so Gallery stays pure). */
    val KINDLE_EBOOK_EXTENSIONS: Set<String> = setOf("mobi", "azw", "azw3", "kf8")

    /** Rich-document reader extensions rendered via unified `RichDocumentBlock` AST (kept out of [ALL_SPECS]). */
    val RICH_DOCUMENT_EXTENSIONS: Set<String> = setOf("epub", "fb2", "docx", "odt", "html", "htm", "xhtml", "md", "markdown")

    val EBOOK_AND_RICH_DOC_EXTENSIONS: Set<String> = KINDLE_EBOOK_EXTENSIONS + RICH_DOCUMENT_EXTENSIONS

    fun isKindleEbookExtension(ext: String?): Boolean = normalizeExtension(ext) in KINDLE_EBOOK_EXTENSIONS

    fun isRichDocumentExtension(ext: String?): Boolean = normalizeExtension(ext) in EBOOK_AND_RICH_DOC_EXTENSIONS

    /** MIME types accepted by OpenDocument pickers for sidecar subtitles. */
    val SUBTITLE_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "application/x-subrip",
        "text/vtt",
        "text/x-ssa",
        "text/plain",
        "application/octet-stream"
    )

    /** MIME types accepted by OpenDocument pickers for audio, tracker modules, and MIDI files. */
    val AUDIO_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "audio/*",
        "application/octet-stream"
    )

    /** MIME types accepted by OpenDocument pickers for Media Studio (includes octet-stream for trackers/RAW/JXL). */
    val STUDIO_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "video/*",
        "audio/*",
        "image/*",
        "application/octet-stream"
    )

    /** MIME types accepted by OpenDocument pickers for all photo, vector, exotic, and Camera RAW formats. */
    val PHOTO_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "image/*",
        "application/octet-stream"
    )

    /** MIME types accepted by OpenDocument pickers for SVG/SVGZ vector files. */
    val SVG_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "image/svg+xml",
        "application/octet-stream",
        "image/*"
    )

    val ANIMATED_IMAGE_EXTENSIONS: Set<String> = setOf("gif", "webp", "apng", "png", "jxl")

    fun isAnimatedImageExtension(ext: String?): Boolean = normalizeExtension(ext) in ANIMATED_IMAGE_EXTENSIONS

    fun isSvgExtension(ext: String?): Boolean = normalizeExtension(ext) in setOf("svg", "svgz")

    fun isSubtitleExtension(ext: String?): Boolean = normalizeExtension(ext) in SUBTITLE_EXTENSIONS

    fun normalizeExtension(ext: String?): String =
        ext.orEmpty().trim().trimStart('.').lowercase(Locale.US)

    fun fromExtension(ext: String?): MediaFormatSpec? =
        byExtension[normalizeExtension(ext)]

    fun fromFileName(fileName: String?): MediaFormatSpec? {
        if (fileName.isNullOrBlank()) return null
        val dot = fileName.lastIndexOf('.')
        if (dot < 0 || dot == fileName.lastIndex) return null
        return fromExtension(fileName.substring(dot + 1))
    }

    fun fromMimeType(mimeType: String?): MediaFormatSpec? {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank() || clean == "application/octet-stream" || clean == "*/*") return null
        return byMime[clean]
    }

    /**
     * Resolves a [MediaFormatSpec] by extension first, then MIME type, then optional magic header bytes.
     */
    fun resolve(
        fileName: String? = null,
        extension: String? = null,
        mimeType: String? = null,
        magicHeader: ByteArray? = null
    ): MediaFormatSpec? {
        fromExtension(extension)?.let { return it }
        fromFileName(fileName)?.let { return it }
        fromMimeType(mimeType)?.let { return it }
        if (magicHeader != null && magicHeader.size >= 4) {
            val sniffed = MediaMagicSniffer.sniffBytes(magicHeader)
            fromExtension(sniffed.detectedExtension)?.let { return it }
            fromMimeType(sniffed.detectedMime)?.let { return it }
        }
        return null
    }

    fun isSupportedExtension(ext: String?): Boolean = normalizeExtension(ext) in byExtension

    fun isSupportedFileName(fileName: String?): Boolean = fromFileName(fileName) != null

    fun isStandardMediaStoreIndexed(ext: String?): Boolean {
        val spec = fromExtension(ext) ?: return false
        return !spec.oftenSkippedByMediaStore
    }

    fun isTrackerExtension(ext: String?): Boolean = normalizeExtension(ext) in TRACKER_EXTENSIONS

    fun isChiptuneExtension(ext: String?): Boolean = normalizeExtension(ext) in CHIPTUNE_EXTENSIONS

    fun isMidiExtension(ext: String?): Boolean = normalizeExtension(ext) in MIDI_EXTENSIONS

    fun isSynthPcmExtension(ext: String?): Boolean {
        val n = normalizeExtension(ext)
        return n in TRACKER_EXTENSIONS || n in CHIPTUNE_EXTENSIONS || n in setOf("mid", "midi", "kar")
    }

    fun isAudioLikeExtension(ext: String?): Boolean = normalizeExtension(ext) in ALL_AUDIO_LIKE_EXTENSIONS

    fun isRawOrExoticImage(extension: String?, mimeType: String? = null): Boolean {
        val spec = fromExtension(extension) ?: fromMimeType(mimeType)
        if (spec != null) return spec.isRawOrExotic
        val mime = mimeType?.lowercase(Locale.US).orEmpty()
        return mime.contains("dng") ||
            mime.contains("raw") ||
            mime.contains("jxl") ||
            mime.contains("tiff") ||
            mime.contains("photoshop") ||
            mime.contains("psd") ||
            mime.contains("qoi") ||
            mime.contains("svg") ||
            mime.contains("avif")
    }

    fun computeFormatBadge(extension: String?, mimeType: String? = null, isVideo: Boolean = false): String? {
        val spec = fromExtension(extension)
        if (spec != null) return spec.badgeLabel
        val mime = mimeType?.lowercase(Locale.US).orEmpty()
        if (isVideo) return null
        return when {
            mime.contains("x-adobe-dng") -> "DNG"
            mime.contains("raw") -> "RAW"
            mime.contains("jxl") -> "JXL"
            mime.contains("tiff") -> "TIFF"
            mime.contains("photoshop") || mime.contains("psd") -> "PSD"
            mime.contains("qoi") -> "QOI"
            mime.contains("svg") -> "SVG"
            mime == "image/gif" -> "GIF"
            mime.contains("avif") -> "AVIF"
            mime.contains("heif") || mime.contains("heic") -> "HEIC"
            else -> null
        }
    }

    fun guessMimeType(extension: String?, fallbackFamily: MediaFamily = MediaFamily.IMAGE): String {
        fromExtension(extension)?.let { return it.canonicalMime }
        return when (fallbackFamily) {
            MediaFamily.VIDEO -> "video/*"
            MediaFamily.AUDIO, MediaFamily.TRACKER, MediaFamily.MIDI -> "audio/*"
            MediaFamily.IMAGE -> "image/*"
        }
    }

    fun resolvePlaybackRoute(
        extension: String? = null,
        mimeType: String? = null,
        videoMimeTypes: List<String> = emptyList(),
        audioMimeTypes: List<String> = emptyList(),
        subtitleMimeTypes: List<String> = emptyList(),
        hasDeviceDecoderForMime: (String) -> Boolean = { false }
    ): PlaybackRoute {
        val spec = fromExtension(extension) ?: fromMimeType(mimeType)
        if (spec != null) {
            when (spec.playbackRoute) {
                PlaybackRoute.MEDIA3_SYNTH_PCM,
                PlaybackRoute.LIBVLC_MODPLUG,
                PlaybackRoute.ANDROID_MIDI_PLAYER,
                PlaybackRoute.LIBVLC_PRIMARY,
                PlaybackRoute.IMAGE_VIEWER -> return spec.playbackRoute
                PlaybackRoute.MEDIA3_PRIMARY -> {
                    if (spec.extension == "apv" && !hasDeviceDecoderForMime("video/apv")) {
                        return PlaybackRoute.LIBVLC_PRIMARY
                    }
                    if ((spec.extension == "ac3" || spec.extension == "eac3") &&
                        !hasDeviceDecoderForMime(spec.canonicalMime)
                    ) {
                        return PlaybackRoute.LIBVLC_PRIMARY
                    }
                }
            }
        }
        if (videoMimeTypes.any { mime ->
                val lower = mime.lowercase(Locale.US)
                LIBVLC_PREFERRED_VIDEO_CODEC_HINTS.any { lower.contains(it) } ||
                    (lower.contains("apv") && !hasDeviceDecoderForMime("video/apv"))
            }
        ) {
            return PlaybackRoute.LIBVLC_PRIMARY
        }
        if (audioMimeTypes.any { mime ->
                val lower = mime.lowercase(Locale.US)
                LIBVLC_PREFERRED_AUDIO_CODEC_HINTS.any { lower.contains(it) } ||
                    (DEVICE_DEPENDENT_MEDIA3_AUDIO_HINTS.any { lower.contains(it) } &&
                        !hasDeviceDecoderForMime(lower))
            }
        ) {
            return PlaybackRoute.LIBVLC_PRIMARY
        }
        if (subtitleMimeTypes.any { mime ->
                val lower = mime.lowercase(Locale.US)
                LIBVLC_PREFERRED_SUBTITLE_HINTS.any { lower.contains(it) }
            }
        ) {
            return PlaybackRoute.LIBVLC_PRIMARY
        }
        return PlaybackRoute.MEDIA3_PRIMARY
    }
}
