package com.danielsapps.suite1337.core.conversion

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale
import java.util.UUID

enum class ConversionDomain(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    IMAGE(R.string.conversion_domain_image),
    RAW_PHOTO(R.string.conversion_domain_raw),
    VECTOR_SVG(R.string.conversion_domain_svg),
    VIDEO(R.string.conversion_domain_video),
    AUDIO(R.string.conversion_domain_audio),
    EBOOK_AND_DOCUMENT(R.string.conversion_domain_ebook_doc),
    EMAIL(R.string.conversion_domain_email),
    SLIDES_AND_XPS(R.string.conversion_domain_slides),
    IWORK_BUNDLE(R.string.conversion_domain_iwork),
    COMIC(R.string.conversion_domain_comic),
    ARCHIVE(R.string.conversion_domain_archive),
    TIMED_TEXT(R.string.conversion_domain_timed_text),
    PLAYLIST(R.string.conversion_domain_playlist),
    STRUCTURED_DATA_AND_XLSX(R.string.conversion_domain_data),
    SQLITE_DATABASE(R.string.conversion_domain_sqlite),
    FONT_COLLECTION(R.string.conversion_domain_font),
    TORRENT_AND_CHECKSUM(R.string.conversion_domain_torrent),
    COLOR_LUT(R.string.conversion_domain_lut),
    PKI_CERTIFICATE(R.string.conversion_domain_pki),
    CONTACT_CALENDAR(R.string.conversion_domain_pim),
    TELEPHONY_BACKUP(R.string.conversion_domain_telephony);

    fun isVisible(settings: AppSettings): Boolean = when (this) {
        IMAGE -> settings.isFeatureVisible(AppFeature.BATCH_IMAGE)
        RAW_PHOTO -> settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)
        VECTOR_SVG -> settings.isFeatureVisible(AppFeature.SVG_ANIMATED_FRAME_TOOLS)
        VIDEO, AUDIO -> settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)
        EBOOK_AND_DOCUMENT, EMAIL, SLIDES_AND_XPS, IWORK_BUNDLE ->
            settings.isFeatureVisible(AppFeature.BOOKS_DOCS_SHELF) ||
                settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)
        COMIC, ARCHIVE -> settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)
        TIMED_TEXT -> settings.isFeatureVisible(AppFeature.SUBTITLES)
        PLAYLIST -> settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS)
        STRUCTURED_DATA_AND_XLSX, FONT_COLLECTION, CONTACT_CALENDAR ->
            settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)
        SQLITE_DATABASE -> settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)
        TORRENT_AND_CHECKSUM, PKI_CERTIFICATE ->
            settings.isFeatureVisible(AppFeature.FILE_EXPLORER)
        COLOR_LUT -> settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)
        TELEPHONY_BACKUP ->
            settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)
    }

    companion object {
        fun fromName(raw: String?): ConversionDomain? =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}

enum class ConversionOptionKind {
    QUALITY,
    COMIC_TRANSCODE,
    ARCHIVE_ENCRYPTION,
    PDF_A_2B,
    SUBTITLE_CONTROLS,
    PLAYLIST_REMAP,
    ICO_SIZES,
    PKI_PASSPHRASE,
    EMAIL_ATTACHMENTS,
    NEURAL_TTS_AUDIOBOOK,
    LONG_IMAGE_CONTROLS
}

enum class ComicPageTranscodeFormat(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ORIGINAL("original", R.string.conversion_opt_comic_original),
    WEBP("webp", R.string.conversion_opt_comic_webp),
    AVIF("avif", R.string.conversion_opt_comic_avif);

    companion object {
        fun fromId(raw: String?): ComicPageTranscodeFormat =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: ORIGINAL
    }
}

enum class ConversionDestinationMode {
    SAME_FOLDER_AS_SOURCE,
    EXPORT_DESTINATION_MANAGER;

    companion object {
        fun fromName(raw: String?): ConversionDestinationMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SAME_FOLDER_AS_SOURCE
    }
}

enum class SubtitleFpsPreset(
    val id: String,
    val label: String,
    val fps: Double?
) {
    ORIGINAL("orig", "Original", null),
    FPS_23_976("23.976", "23.976", 24000.0 / 1001.0),
    FPS_24("24", "24", 24.0),
    FPS_25("25", "25", 25.0),
    FPS_29_97("29.97", "29.97", 30000.0 / 1001.0),
    FPS_30("30", "30", 30.0);

    companion object {
        fun fromId(raw: String?): SubtitleFpsPreset =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: ORIGINAL
    }
}

data class ConversionSourceRef(
    val mountId: String? = null,
    val path: String? = null,
    val uriString: String,
    val displayName: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val isDirectory: Boolean = false
) {
    val compoundExtension: String
        get() = extractCompoundExtension(displayName)

    fun toJson(): ImmichJsonObject = ImmichJson.objWithNulls(
        "mountId" to mountId,
        "path" to path,
        "uriString" to uriString,
        "displayName" to displayName,
        "mimeType" to mimeType,
        "sizeBytes" to sizeBytes,
        "isDirectory" to isDirectory
    )

    companion object {
        private val COMPOUND_EXTENSIONS = listOf(
            "fb2.zip",
            "tar.gz",
            "tar.bz2",
            "tar.xz",
            "tar.zst",
            "tar.zstd",
            "magnet.txt"
        )

        fun extractCompoundExtension(fileName: String): String {
            val clean = fileName.trim().lowercase(Locale.US)
            for (compound in COMPOUND_EXTENSIONS) {
                if (clean.endsWith(".$compound") && clean.length > compound.length + 1) {
                    return compound
                }
            }
            val dot = clean.lastIndexOf('.')
            return if (dot >= 0 && dot < clean.lastIndex) clean.substring(dot + 1) else ""
        }

        fun stripCompoundExtension(fileName: String): String {
            val clean = fileName.trim()
            val ext = extractCompoundExtension(clean)
            return if (ext.isNotEmpty() && clean.lowercase(Locale.US).endsWith(".$ext")) {
                clean.dropLast(ext.length + 1).ifBlank { "converted" }
            } else {
                clean.ifBlank { "converted" }
            }
        }

        fun fromJson(obj: ImmichJsonObject): ConversionSourceRef = ConversionSourceRef(
            mountId = obj.nonBlankString("mountId")?.takeIf { it != "null" },
            path = obj.nonBlankString("path")?.takeIf { it != "null" },
            uriString = obj.string("uriString").orEmpty(),
            displayName = obj.string("displayName") ?: "file",
            mimeType = obj.string("mimeType") ?: "application/octet-stream",
            sizeBytes = (obj.long("sizeBytes") ?: 0L).coerceAtLeast(0L),
            isDirectory = obj.boolean("isDirectory") ?: false
        )
    }
}

/**
 * Conversion options persisted in batch specs.
 * Secrets (archive AES-256 / PKCS#12 passphrases) are NEVER written to JSON or Room;
 * only an ephemeral key pointing into `ArchiveSessionPasswordStore` is carried.
 */
data class ConversionOptions(
    val quality: Int = 88,
    val comicPageFormat: ComicPageTranscodeFormat = ComicPageTranscodeFormat.ORIGINAL,
    val comicMaxEdgePx: Int = 0,
    val encryptArchiveAes256: Boolean = false,
    val ephemeralSecretKey: String? = null,
    val pdfA2b: Boolean = false,
    val subtitleOffsetMs: Long = 0L,
    val subtitleSourceFps: SubtitleFpsPreset = SubtitleFpsPreset.ORIGINAL,
    val subtitleTargetFps: SubtitleFpsPreset = SubtitleFpsPreset.ORIGINAL,
    val stripSdhTags: Boolean = false,
    val playlistRemapFromPrefix: String = "",
    val playlistRemapToPrefix: String = "",
    val icoSizes: List<Int> = DEFAULT_ICO_SIZES,
    val extractEmailAttachments: Boolean = true,
    val destinationMode: ConversionDestinationMode = ConversionDestinationMode.SAME_FOLDER_AS_SOURCE,
    val neuralTtsVoiceId: String = "af_heart",
    val neuralTtsSpeed: Float = 1.0f,
    val neuralTtsCodec: String = "AAC",
    val neuralTtsExportSrt: Boolean = false,
    val neuralTtsExportSmil: Boolean = false,
    val longImageWidthCapPx: Int = 1440,
    val longImageDividerHairline: Boolean = true
) {
    fun toJson(): ImmichJsonObject = ImmichJson.objWithNulls(
        "quality" to quality.coerceIn(1, 100),
        "comicPageFormat" to comicPageFormat.id,
        "comicMaxEdgePx" to comicMaxEdgePx.coerceAtLeast(0),
        "encryptArchiveAes256" to encryptArchiveAes256,
        "ephemeralSecretKey" to ephemeralSecretKey,
        "pdfA2b" to pdfA2b,
        "subtitleOffsetMs" to subtitleOffsetMs,
        "subtitleSourceFps" to subtitleSourceFps.id,
        "subtitleTargetFps" to subtitleTargetFps.id,
        "stripSdhTags" to stripSdhTags,
        "playlistRemapFromPrefix" to playlistRemapFromPrefix,
        "playlistRemapToPrefix" to playlistRemapToPrefix,
        "icoSizes" to ImmichJson.arr(icoSizes),
        "extractEmailAttachments" to extractEmailAttachments,
        "destinationMode" to destinationMode.name,
        "neuralTtsVoiceId" to neuralTtsVoiceId,
        "neuralTtsSpeed" to neuralTtsSpeed.toDouble(),
        "neuralTtsCodec" to neuralTtsCodec,
        "neuralTtsExportSrt" to neuralTtsExportSrt,
        "neuralTtsExportSmil" to neuralTtsExportSmil,
        "longImageWidthCapPx" to longImageWidthCapPx.coerceIn(1080, 2160),
        "longImageDividerHairline" to longImageDividerHairline
    )

    companion object {
        val DEFAULT_ICO_SIZES: List<Int> = listOf(16, 32, 48, 64, 128, 256)

        fun fromJson(obj: ImmichJsonObject?): ConversionOptions {
            if (obj == null) return ConversionOptions()
            val icoArr = obj.array("icoSizes")
            val sizes = if (icoArr != null && icoArr.size > 0) {
                icoArr.elements
                    .mapNotNull { (it as? ImmichJsonPrimitive)?.asInt }
                    .filter { it in 16..256 }
                    .distinct()
                    .sorted()
                    .ifEmpty { DEFAULT_ICO_SIZES }
            } else {
                DEFAULT_ICO_SIZES
            }
            return ConversionOptions(
                quality = (obj.int("quality") ?: 88).coerceIn(1, 100),
                comicPageFormat = ComicPageTranscodeFormat.fromId(obj.string("comicPageFormat")),
                comicMaxEdgePx = (obj.int("comicMaxEdgePx") ?: 0).coerceAtLeast(0),
                encryptArchiveAes256 = obj.boolean("encryptArchiveAes256") ?: false,
                ephemeralSecretKey = obj.nonBlankString("ephemeralSecretKey")?.takeIf { it != "null" },
                pdfA2b = obj.boolean("pdfA2b") ?: false,
                subtitleOffsetMs = obj.long("subtitleOffsetMs") ?: 0L,
                subtitleSourceFps = SubtitleFpsPreset.fromId(obj.string("subtitleSourceFps")),
                subtitleTargetFps = SubtitleFpsPreset.fromId(obj.string("subtitleTargetFps")),
                stripSdhTags = obj.boolean("stripSdhTags") ?: false,
                playlistRemapFromPrefix = obj.string("playlistRemapFromPrefix").orEmpty(),
                playlistRemapToPrefix = obj.string("playlistRemapToPrefix").orEmpty(),
                icoSizes = sizes,
                extractEmailAttachments = obj.boolean("extractEmailAttachments") ?: true,
                destinationMode = ConversionDestinationMode.fromName(obj.string("destinationMode")),
                neuralTtsVoiceId = obj.nonBlankString("neuralTtsVoiceId") ?: "af_heart",
                neuralTtsSpeed = (obj.string("neuralTtsSpeed")?.toFloatOrNull() ?: 1.0f).coerceIn(0.5f, 2.5f),
                neuralTtsCodec = obj.nonBlankString("neuralTtsCodec") ?: "AAC",
                neuralTtsExportSrt = obj.boolean("neuralTtsExportSrt") ?: false,
                neuralTtsExportSmil = obj.boolean("neuralTtsExportSmil") ?: false,
                longImageWidthCapPx = (obj.int("longImageWidthCapPx") ?: 1440).coerceIn(1080, 2160),
                longImageDividerHairline = obj.boolean("longImageDividerHairline") ?: true
            )
        }
    }
}

data class ConversionTargetDescriptor(
    val id: String,
    val domain: ConversionDomain,
    val outputExtension: String,
    val outputMimeType: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int,
    val requiredFeatures: Set<AppFeature> = emptySet(),
    val requireAnyFeature: Set<AppFeature> = emptySet(),
    val supportedOptions: Set<ConversionOptionKind> = emptySet(),
    val producesBundleDirectory: Boolean = false
) {
    fun isVisible(settings: AppSettings): Boolean {
        if (requiredFeatures.any { !settings.isFeatureVisible(it) }) return false
        if (requireAnyFeature.isNotEmpty() && requireAnyFeature.none { settings.isFeatureVisible(it) }) {
            return false
        }
        return domain.isVisible(settings)
    }
}

data class FormatConversionBatchSpec(
    val batchId: String = UUID.randomUUID().toString(),
    val targetId: String,
    val domain: ConversionDomain,
    val sources: List<ConversionSourceRef>,
    val options: ConversionOptions = ConversionOptions()
) {
    fun toJsonString(): String = ImmichJson.stringify(
        ImmichJson.obj(
            "batchId" to batchId,
            "targetId" to targetId,
            "domain" to domain.name,
            "sources" to ImmichJson.arr(sources.map { it.toJson() }),
            "options" to options.toJson()
        )
    )

    companion object {
        fun fromJsonString(raw: String): FormatConversionBatchSpec {
            val obj = ImmichJson.parseObjectOrNull(raw)
                ?: throw IllegalArgumentException("Invalid conversion batch spec JSON.")
            val arr = obj.array("sources")
                ?: throw IllegalArgumentException("Missing sources array in conversion batch spec.")
            val sources = arr.objects().map { ConversionSourceRef.fromJson(it) }
            val domain = ConversionDomain.fromName(obj.string("domain"))
                ?: ConversionDomain.EBOOK_AND_DOCUMENT
            val targetId = obj.nonBlankString("targetId")
                ?: throw IllegalArgumentException("Missing targetId in conversion batch spec.")
            return FormatConversionBatchSpec(
                batchId = obj.nonBlankString("batchId") ?: UUID.randomUUID().toString(),
                targetId = targetId,
                domain = domain,
                sources = sources,
                options = ConversionOptions.fromJson(obj.obj("options"))
            )
        }
    }
}

data class ConversionItemResult(
    val source: ConversionSourceRef,
    val primaryOutputUriString: String,
    val outputDisplayName: String,
    val outputMountId: String? = null,
    val outputPath: String? = null,
    val extraOutputUris: List<String> = emptyList()
)

data class FormatConversionCompletionEvent(
    val batchId: String,
    val affectedMountPaths: Set<Pair<String, String>>,
    val succeededCount: Int,
    val failedCount: Int,
    val cancelled: Boolean
)
