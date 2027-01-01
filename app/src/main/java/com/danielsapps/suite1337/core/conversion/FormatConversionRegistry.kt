package com.danielsapps.suite1337.core.conversion

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.share.IncomingShareBatch

/**
 * Single capability-gated registry mapping source files (or image folders) to everyday,
 * document, e-book, comic, archive, timed-text, spreadsheet, database, and dev/homelab
 * target formats. Zero extra drawer screens are added.
 */
object FormatConversionRegistry {

    // Canonical target IDs
    const val IMG_JPG = "img_jpg"
    const val IMG_PNG = "img_png"
    const val IMG_WEBP = "img_webp"
    const val IMG_AVIF = "img_avif"
    const val IMG_PDF = "img_pdf"
    const val IMG_PSD = "img_psd"
    const val SVG_VECTOR_PDF = "svg_vector_pdf"
    const val ICON_ICO = "icon_ico"
    const val ICON_ICNS = "icon_icns"
    const val ICON_PNG = "icon_png"

    const val VID_GIF = "vid_gif"
    const val VID_WEBP = "vid_webp"
    const val VID_MP4_REMUX = "vid_mp4_remux"
    const val VID_MP3 = "vid_mp3"
    const val VID_FLAC = "vid_flac"
    const val VID_WAV = "vid_wav"
    const val VID_M4A = "vid_m4a"
    const val VID_OPUS = "vid_opus"

    const val AUD_MP3 = "aud_mp3"
    const val AUD_M4A = "aud_m4a"
    const val AUD_OPUS = "aud_opus"
    const val AUD_WAV = "aud_wav"
    const val AUD_FLAC = "aud_flac"

    const val DOC_EPUB3 = "doc_epub3"
    const val DOC_PDF = "doc_pdf"
    const val DOC_PDFA2B = "doc_pdfa2b"
    const val DOC_DOCX = "doc_docx"
    const val DOC_MD = "doc_md"
    const val DOC_HTML = "doc_html"
    const val DOC_TXT = "doc_txt"
    const val DOC_NEURAL_M4B = "doc_neural_m4b"
    const val DOC_PPTX = "doc_pptx"
    const val DOC_XLSX = "doc_xlsx"
    const val DOC_LONG_JPG = "doc_long_jpg"
    const val DOC_LONG_PNG = "doc_long_png"
    const val DOC_LONG_WEBP = "doc_long_webp"

    const val EML_PDF = "eml_pdf"
    const val EML_HTML = "eml_html"
    const val EML_TXT = "eml_txt"

    const val SLIDE_PDF = "slide_pdf"
    const val SLIDE_PNG_DECK = "slide_png_deck"
    const val SLIDE_NOTES_MD = "slide_notes_md"

    const val IWORK_PREVIEW_PDF = "iwork_preview_pdf"
    const val IWORK_MEDIA_BUNDLE = "iwork_media_bundle"

    const val COMIC_CBZ = "comic_cbz"
    const val ARCH_ZIP = "arch_zip"
    const val ARCH_7Z = "arch_7z"
    const val ARCH_TAR_ZST = "arch_tar_zst"

    const val SUB_SRT = "sub_srt"
    const val SUB_VTT = "sub_vtt"
    const val SUB_ASS = "sub_ass"
    const val SUB_LRC = "sub_lrc"
    const val SUB_WHISPER_JSON = "sub_whisper_json"
    const val SUB_SMIL = "sub_smil"
    const val SUB_TXT = "sub_txt"

    const val PL_M3U8 = "pl_m3u8"
    const val PL_PLS = "pl_pls"
    const val PL_XSPF = "pl_xspf"

    const val DATA_CSV = "data_csv"
    const val DATA_TSV = "data_tsv"
    const val DATA_JSON = "data_json"
    const val DATA_JSONL = "data_jsonl"
    const val DATA_YAML = "data_yaml"
    const val DATA_TOML = "data_toml"
    const val DATA_XML = "data_xml"
    const val DATA_XLSX = "data_xlsx"
    const val DATA_SQLITE = "data_sqlite"

    const val SQLITE_SQL_DUMP = "sqlite_sql_dump"
    const val SQLITE_CSV = "sqlite_csv"
    const val SQLITE_JSON = "sqlite_json"
    const val SQLITE_XLSX = "sqlite_xlsx"

    const val FONT_WOFF = "font_woff"
    const val FONT_TTF = "font_ttf"
    const val FONT_TTC_UNPACK = "font_ttc_unpack"

    const val TORRENT_MAGNET = "torrent_magnet"
    const val MAGNET_TORRENT = "magnet_torrent"
    const val CHECKSUM_SFV = "checksum_sfv"
    const val CHECKSUM_MD5 = "checksum_md5"
    const val CHECKSUM_SHA256 = "checksum_sha256"

    const val LUT_CUBE = "lut_cube"
    const val LUT_3DL = "lut_3dl"
    const val LUT_HALD_CLUT = "lut_hald_clut"

    const val PKI_PEM = "pki_pem"
    const val PKI_DER = "pki_der"
    const val PKI_P12 = "pki_p12"

    const val PIM_CSV = "pim_csv"
    const val PIM_JSON = "pim_json"
    const val PIM_VCF = "pim_vcf"
    const val PIM_ICS = "pim_ics"

    const val TELEPHONY_PDF = "telephony_pdf"
    const val TELEPHONY_HTML = "telephony_html"
    const val TELEPHONY_CSV = "telephony_csv"
    const val TELEPHONY_JSON = "telephony_json"

    // Source extension sets
    val IMAGE_EXTS = setOf("heic", "heif", "avif", "webp", "jxl", "psd", "tif", "tiff", "bmp", "qoi", "png", "jpg", "jpeg", "gif")
    val LAYER_PROJECT_EXTS = setOf("1337layers")
    val RAW_EXTS = setOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "pef", "srw", "sr2", "kdc", "mrw")
    val SVG_EXTS = setOf("svg", "svgz")
    val ICON_EXTS = setOf("ico", "icns")
    val VIDEO_EXTS = setOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "ts", "m2ts", "flv", "wmv", "ogv", "3gp")
    val AUDIO_EXTS = setOf("opus", "ogg", "oga", "amr", "wma", "flac", "wav", "mp3", "m4a", "aac", "aiff", "aif", "wv", "ape", "ac3")
    val SYNTH_TRACKER_MIDI_EXTS = setOf(
        "mod", "xm", "it", "s3m", "mptm", "med", "669", "mtm", "okt", "far", "umx",
        "mid", "midi", "kar",
        "spc", "nsf", "nsfe", "vgm", "vgz", "gbs", "hes", "ay", "kss", "sap"
    )
    val RICH_DOC_EXTS = setOf("mobi", "azw", "azw3", "kf8", "fb2", "fb2.zip", "epub", "docx", "odt", "rtf", "html", "xhtml", "htm", "md", "markdown", "txt", "pdf")
    val EMAIL_EXTS = setOf("eml", "mbox")
    val SLIDES_EXTS = setOf("pptx", "odp", "oxps", "xps")
    val IWORK_EXTS = setOf("pages", "numbers", "key")
    val COMIC_EXTS = setOf("cbr", "cb7", "cbt", "cbz")
    val ARCHIVE_EXTS = setOf("rar", "rar5", "7z", "tar", "tar.gz", "tgz", "tar.bz2", "tbz2", "tbz", "tar.xz", "txz", "tar.zst", "tar.zstd", "tzst", "zip")
    val TIMED_TEXT_EXTS = setOf("srt", "vtt", "ass", "ssa", "lrc", "smil", "json", "txt")
    val SUBTITLE_PRIMARY_EXTS = setOf("srt", "vtt", "ass", "ssa", "lrc", "smil")
    val PLAYLIST_EXTS = setOf("m3u", "m3u8", "pls", "xspf")
    val DATA_EXTS = setOf("csv", "tsv", "json", "jsonl", "ndjson", "yaml", "yml", "toml", "xml", "xlsx")
    val SQLITE_EXTS = setOf("sqlite", "sqlite3", "db")
    val FONT_SFNT_EXTS = setOf("ttf", "otf")
    val FONT_WEB_EXTS = setOf("woff")
    val FONT_COLLECTION_EXTS = setOf("ttc")
    val TORRENT_EXTS = setOf("torrent")
    val MAGNET_EXTS = setOf("magnet", "magnet.txt")
    val LUT_EXTS = setOf("cube", "3dl")
    val PKI_EXTS = setOf("pem", "crt", "cer", "der", "p12", "pfx")
    val PIM_EXTS = setOf("vcf", "ics")

    private enum class SourceFamily {
        IMAGE,
        LAYER_PROJECT,
        RAW_PHOTO,
        VECTOR_SVG,
        ICON,
        VIDEO,
        AUDIO,
        RICH_DOC,
        EMAIL,
        SLIDES,
        IWORK,
        COMIC,
        COMIC_FOLDER,
        ARCHIVE,
        TIMED_TEXT,
        PLAYLIST,
        STRUCTURED_DATA,
        SQLITE,
        FONT_SFNT,
        FONT_WOFF,
        FONT_TTC,
        TORRENT,
        MAGNET,
        LUT,
        PKI,
        VCF,
        ICS,
        TELEPHONY_BACKUP
    }

    val ALL_TARGETS: Map<String, ConversionTargetDescriptor> = listOf(
        // Image & RAW
        ConversionTargetDescriptor(IMG_JPG, ConversionDomain.IMAGE, "jpg", "image/jpeg", R.string.conversion_target_jpg, R.string.conversion_target_jpg_sub, supportedOptions = setOf(ConversionOptionKind.QUALITY)),
        ConversionTargetDescriptor(IMG_PNG, ConversionDomain.IMAGE, "png", "image/png", R.string.conversion_target_png, R.string.conversion_target_png_sub),
        ConversionTargetDescriptor(IMG_WEBP, ConversionDomain.IMAGE, "webp", "image/webp", R.string.conversion_target_webp, R.string.conversion_target_webp_sub, supportedOptions = setOf(ConversionOptionKind.QUALITY)),
        ConversionTargetDescriptor(IMG_AVIF, ConversionDomain.IMAGE, "avif", "image/avif", R.string.conversion_target_avif, R.string.conversion_target_avif_sub, supportedOptions = setOf(ConversionOptionKind.QUALITY)),
        ConversionTargetDescriptor(IMG_PDF, ConversionDomain.IMAGE, "pdf", "application/pdf", R.string.conversion_target_pdf, R.string.conversion_target_pdf_sub, requireAnyFeature = setOf(AppFeature.PDF_DOCUMENT_SCANNER, AppFeature.BOOKS_DOCS_SHELF)),
        ConversionTargetDescriptor(IMG_PSD, ConversionDomain.IMAGE, "psd", "image/vnd.adobe.photoshop", R.string.conversion_target_psd, R.string.conversion_target_psd_sub),
        ConversionTargetDescriptor(ICON_ICO, ConversionDomain.IMAGE, "ico", "image/x-icon", R.string.conversion_target_ico, R.string.conversion_target_ico_sub, supportedOptions = setOf(ConversionOptionKind.ICO_SIZES)),
        ConversionTargetDescriptor(ICON_ICNS, ConversionDomain.IMAGE, "icns", "image/icns", R.string.conversion_target_icns, R.string.conversion_target_icns_sub),
        ConversionTargetDescriptor(ICON_PNG, ConversionDomain.IMAGE, "png", "image/png", R.string.conversion_target_png, R.string.conversion_target_png_sub),
        ConversionTargetDescriptor(SVG_VECTOR_PDF, ConversionDomain.VECTOR_SVG, "pdf", "application/pdf", R.string.conversion_target_vector_pdf, R.string.conversion_target_vector_pdf_sub),

        // Video
        ConversionTargetDescriptor(VID_GIF, ConversionDomain.VIDEO, "gif", "image/gif", R.string.conversion_target_anim_gif, R.string.conversion_target_anim_gif_sub, requiredFeatures = setOf(AppFeature.GIF_WEBP)),
        ConversionTargetDescriptor(VID_WEBP, ConversionDomain.VIDEO, "webp", "image/webp", R.string.conversion_target_anim_webp, R.string.conversion_target_anim_webp_sub, requiredFeatures = setOf(AppFeature.GIF_WEBP), supportedOptions = setOf(ConversionOptionKind.QUALITY)),
        ConversionTargetDescriptor(VID_MP4_REMUX, ConversionDomain.VIDEO, "mp4", "video/mp4", R.string.conversion_target_mp4_remux, R.string.conversion_target_mp4_remux_sub),
        ConversionTargetDescriptor(VID_MP3, ConversionDomain.VIDEO, "mp3", "audio/mpeg", R.string.conversion_target_mp3, R.string.conversion_target_mp3_sub, requiredFeatures = setOf(AppFeature.EXTRACT_AUDIO)),
        ConversionTargetDescriptor(VID_FLAC, ConversionDomain.VIDEO, "flac", "audio/flac", R.string.conversion_target_flac, R.string.conversion_target_flac_sub, requiredFeatures = setOf(AppFeature.EXTRACT_AUDIO)),
        ConversionTargetDescriptor(VID_WAV, ConversionDomain.VIDEO, "wav", "audio/wav", R.string.conversion_target_wav, R.string.conversion_target_wav_sub, requiredFeatures = setOf(AppFeature.EXTRACT_AUDIO)),
        ConversionTargetDescriptor(VID_M4A, ConversionDomain.VIDEO, "m4a", "audio/mp4", R.string.conversion_target_m4a, R.string.conversion_target_m4a_sub, requiredFeatures = setOf(AppFeature.EXTRACT_AUDIO)),
        ConversionTargetDescriptor(VID_OPUS, ConversionDomain.VIDEO, "opus", "audio/opus", R.string.conversion_target_opus, R.string.conversion_target_opus_sub, requiredFeatures = setOf(AppFeature.EXTRACT_AUDIO)),

        // Audio
        ConversionTargetDescriptor(AUD_MP3, ConversionDomain.AUDIO, "mp3", "audio/mpeg", R.string.conversion_target_mp3, R.string.conversion_target_mp3_sub),
        ConversionTargetDescriptor(AUD_M4A, ConversionDomain.AUDIO, "m4a", "audio/mp4", R.string.conversion_target_m4a, R.string.conversion_target_m4a_sub),
        ConversionTargetDescriptor(AUD_OPUS, ConversionDomain.AUDIO, "opus", "audio/opus", R.string.conversion_target_opus, R.string.conversion_target_opus_sub),
        ConversionTargetDescriptor(AUD_WAV, ConversionDomain.AUDIO, "wav", "audio/wav", R.string.conversion_target_wav, R.string.conversion_target_wav_sub),
        ConversionTargetDescriptor(AUD_FLAC, ConversionDomain.AUDIO, "flac", "audio/flac", R.string.conversion_target_flac, R.string.conversion_target_flac_sub),

        // Rich-AST Document / E-Book
        ConversionTargetDescriptor(DOC_EPUB3, ConversionDomain.EBOOK_AND_DOCUMENT, "epub", "application/epub+zip", R.string.conversion_target_epub, R.string.conversion_target_epub_sub),
        ConversionTargetDescriptor(DOC_PDF, ConversionDomain.EBOOK_AND_DOCUMENT, "pdf", "application/pdf", R.string.conversion_target_pdf, R.string.conversion_target_pdf_sub, supportedOptions = setOf(ConversionOptionKind.PDF_A_2B)),
        ConversionTargetDescriptor(DOC_PDFA2B, ConversionDomain.EBOOK_AND_DOCUMENT, "pdf", "application/pdf", R.string.conversion_target_pdfa2b, R.string.conversion_target_pdfa2b_sub),
        ConversionTargetDescriptor(DOC_DOCX, ConversionDomain.EBOOK_AND_DOCUMENT, "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", R.string.conversion_target_docx, R.string.conversion_target_docx_sub),
        ConversionTargetDescriptor(DOC_MD, ConversionDomain.EBOOK_AND_DOCUMENT, "md", "text/markdown", R.string.conversion_target_md, R.string.conversion_target_md_sub),
        ConversionTargetDescriptor(DOC_HTML, ConversionDomain.EBOOK_AND_DOCUMENT, "html", "text/html", R.string.conversion_target_html, R.string.conversion_target_html_sub),
        ConversionTargetDescriptor(DOC_TXT, ConversionDomain.EBOOK_AND_DOCUMENT, "txt", "text/plain", R.string.conversion_target_txt, R.string.conversion_target_txt_sub),
        ConversionTargetDescriptor(DOC_NEURAL_M4B, ConversionDomain.EBOOK_AND_DOCUMENT, "m4b", "audio/mp4", R.string.convert_target_doc_neural_m4b, R.string.convert_target_doc_neural_m4b_desc, supportedOptions = setOf(ConversionOptionKind.NEURAL_TTS_AUDIOBOOK)),
        ConversionTargetDescriptor(DOC_PPTX, ConversionDomain.EBOOK_AND_DOCUMENT, "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", R.string.conversion_target_pptx, R.string.conversion_target_pptx_sub),
        ConversionTargetDescriptor(DOC_XLSX, ConversionDomain.EBOOK_AND_DOCUMENT, "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", R.string.conversion_target_xlsx, R.string.conversion_target_xlsx_sub),
        ConversionTargetDescriptor(DOC_LONG_JPG, ConversionDomain.EBOOK_AND_DOCUMENT, "jpg", "image/jpeg", R.string.conversion_target_long_jpg, R.string.conversion_target_long_img_sub, supportedOptions = setOf(ConversionOptionKind.LONG_IMAGE_CONTROLS)),
        ConversionTargetDescriptor(DOC_LONG_PNG, ConversionDomain.EBOOK_AND_DOCUMENT, "png", "image/png", R.string.conversion_target_long_png, R.string.conversion_target_long_img_sub, supportedOptions = setOf(ConversionOptionKind.LONG_IMAGE_CONTROLS)),
        ConversionTargetDescriptor(DOC_LONG_WEBP, ConversionDomain.EBOOK_AND_DOCUMENT, "webp", "image/webp", R.string.conversion_target_long_webp, R.string.conversion_target_long_img_sub, supportedOptions = setOf(ConversionOptionKind.LONG_IMAGE_CONTROLS)),

        // Email
        ConversionTargetDescriptor(EML_PDF, ConversionDomain.EMAIL, "pdf", "application/pdf", R.string.conversion_target_pdf, R.string.conversion_target_pdf_sub, supportedOptions = setOf(ConversionOptionKind.EMAIL_ATTACHMENTS, ConversionOptionKind.PDF_A_2B)),
        ConversionTargetDescriptor(EML_HTML, ConversionDomain.EMAIL, "html", "text/html", R.string.conversion_target_eml_bundle, R.string.conversion_target_eml_bundle_sub, supportedOptions = setOf(ConversionOptionKind.EMAIL_ATTACHMENTS)),
        ConversionTargetDescriptor(EML_TXT, ConversionDomain.EMAIL, "txt", "text/plain", R.string.conversion_target_txt, R.string.conversion_target_txt_sub, supportedOptions = setOf(ConversionOptionKind.EMAIL_ATTACHMENTS)),

        // Slides & XPS
        ConversionTargetDescriptor(SLIDE_PDF, ConversionDomain.SLIDES_AND_XPS, "pdf", "application/pdf", R.string.conversion_target_pdf, R.string.conversion_target_pdf_sub),
        ConversionTargetDescriptor(SLIDE_PNG_DECK, ConversionDomain.SLIDES_AND_XPS, "png", "image/png", R.string.conversion_target_slide_images, R.string.conversion_target_slide_images_sub, producesBundleDirectory = true),
        ConversionTargetDescriptor(SLIDE_NOTES_MD, ConversionDomain.SLIDES_AND_XPS, "md", "text/markdown", R.string.conversion_target_speaker_notes, R.string.conversion_target_speaker_notes_sub),

        // Apple iWork
        ConversionTargetDescriptor(IWORK_PREVIEW_PDF, ConversionDomain.IWORK_BUNDLE, "pdf", "application/pdf", R.string.conversion_target_iwork_pdf, R.string.conversion_target_iwork_pdf_sub),
        ConversionTargetDescriptor(IWORK_MEDIA_BUNDLE, ConversionDomain.IWORK_BUNDLE, "folder", "inode/directory", R.string.conversion_target_iwork_media, R.string.conversion_target_iwork_media_sub, producesBundleDirectory = true),

        // Comics & Archives
        ConversionTargetDescriptor(COMIC_CBZ, ConversionDomain.COMIC, "cbz", "application/vnd.comicbook+zip", R.string.conversion_target_cbz, R.string.conversion_target_cbz_sub, supportedOptions = setOf(ConversionOptionKind.COMIC_TRANSCODE, ConversionOptionKind.QUALITY)),
        ConversionTargetDescriptor(ARCH_ZIP, ConversionDomain.ARCHIVE, "zip", "application/zip", R.string.conversion_target_zip, R.string.conversion_target_zip_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION)),
        ConversionTargetDescriptor(ARCH_7Z, ConversionDomain.ARCHIVE, "7z", "application/x-7z-compressed", R.string.conversion_target_7z, R.string.conversion_target_7z_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION)),
        ConversionTargetDescriptor(ARCH_TAR_ZST, ConversionDomain.ARCHIVE, "tar.zst", "application/zstd", R.string.conversion_target_tar_zst, R.string.conversion_target_tar_zst_sub),

        // Timed Text
        ConversionTargetDescriptor(SUB_SRT, ConversionDomain.TIMED_TEXT, "srt", "application/x-subrip", R.string.conversion_target_srt, R.string.conversion_target_srt_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_VTT, ConversionDomain.TIMED_TEXT, "vtt", "text/vtt", R.string.conversion_target_vtt, R.string.conversion_target_vtt_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_ASS, ConversionDomain.TIMED_TEXT, "ass", "text/x-ssa", R.string.conversion_target_ass, R.string.conversion_target_ass_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_LRC, ConversionDomain.TIMED_TEXT, "lrc", "text/plain", R.string.conversion_target_lrc, R.string.conversion_target_lrc_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_WHISPER_JSON, ConversionDomain.TIMED_TEXT, "json", "application/json", R.string.conversion_target_whisper_json, R.string.conversion_target_whisper_json_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_SMIL, ConversionDomain.TIMED_TEXT, "smil", "application/smil+xml", R.string.conversion_target_smil, R.string.conversion_target_smil_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),
        ConversionTargetDescriptor(SUB_TXT, ConversionDomain.TIMED_TEXT, "txt", "text/plain", R.string.conversion_target_txt, R.string.conversion_target_txt_sub, supportedOptions = setOf(ConversionOptionKind.SUBTITLE_CONTROLS)),

        // Playlists
        ConversionTargetDescriptor(PL_M3U8, ConversionDomain.PLAYLIST, "m3u8", "application/vnd.apple.mpegurl", R.string.conversion_target_m3u8, R.string.conversion_target_m3u8_sub, supportedOptions = setOf(ConversionOptionKind.PLAYLIST_REMAP)),
        ConversionTargetDescriptor(PL_PLS, ConversionDomain.PLAYLIST, "pls", "audio/x-scpls", R.string.conversion_target_pls, R.string.conversion_target_pls_sub, supportedOptions = setOf(ConversionOptionKind.PLAYLIST_REMAP)),
        ConversionTargetDescriptor(PL_XSPF, ConversionDomain.PLAYLIST, "xspf", "application/xspf+xml", R.string.conversion_target_xspf, R.string.conversion_target_xspf_sub, supportedOptions = setOf(ConversionOptionKind.PLAYLIST_REMAP)),

        // Structured Data & XLSX
        ConversionTargetDescriptor(DATA_CSV, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "csv", "text/csv", R.string.conversion_target_csv, R.string.conversion_target_csv_sub),
        ConversionTargetDescriptor(DATA_TSV, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "tsv", "text/tab-separated-values", R.string.conversion_target_tsv, R.string.conversion_target_tsv_sub),
        ConversionTargetDescriptor(DATA_JSON, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "json", "application/json", R.string.conversion_target_json, R.string.conversion_target_json_sub),
        ConversionTargetDescriptor(DATA_JSONL, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "jsonl", "application/x-ndjson", R.string.conversion_target_jsonl, R.string.conversion_target_jsonl_sub),
        ConversionTargetDescriptor(DATA_YAML, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "yaml", "application/yaml", R.string.conversion_target_yaml, R.string.conversion_target_yaml_sub),
        ConversionTargetDescriptor(DATA_TOML, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "toml", "application/toml", R.string.conversion_target_toml, R.string.conversion_target_toml_sub),
        ConversionTargetDescriptor(DATA_XML, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "xml", "application/xml", R.string.conversion_target_xml, R.string.conversion_target_xml_sub),
        ConversionTargetDescriptor(DATA_XLSX, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", R.string.conversion_target_xlsx, R.string.conversion_target_xlsx_sub),
        ConversionTargetDescriptor(DATA_SQLITE, ConversionDomain.STRUCTURED_DATA_AND_XLSX, "sqlite", "application/x-sqlite3", R.string.conversion_target_sqlite, R.string.conversion_target_sqlite_sub, requiredFeatures = setOf(AppFeature.SQLITE_APK_INSPECTOR)),

        // SQLite Database
        ConversionTargetDescriptor(SQLITE_SQL_DUMP, ConversionDomain.SQLITE_DATABASE, "sql", "application/sql", R.string.conversion_target_sql_dump, R.string.conversion_target_sql_dump_sub),
        ConversionTargetDescriptor(SQLITE_CSV, ConversionDomain.SQLITE_DATABASE, "csv", "text/csv", R.string.conversion_target_csv, R.string.conversion_target_csv_sub),
        ConversionTargetDescriptor(SQLITE_JSON, ConversionDomain.SQLITE_DATABASE, "json", "application/json", R.string.conversion_target_json, R.string.conversion_target_json_sub),
        ConversionTargetDescriptor(SQLITE_XLSX, ConversionDomain.SQLITE_DATABASE, "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", R.string.conversion_target_xlsx, R.string.conversion_target_xlsx_sub),

        // Fonts
        ConversionTargetDescriptor(FONT_WOFF, ConversionDomain.FONT_COLLECTION, "woff", "font/woff", R.string.conversion_target_woff, R.string.conversion_target_woff_sub),
        ConversionTargetDescriptor(FONT_TTF, ConversionDomain.FONT_COLLECTION, "ttf", "font/ttf", R.string.conversion_target_ttf, R.string.conversion_target_ttf_sub),
        ConversionTargetDescriptor(FONT_TTC_UNPACK, ConversionDomain.FONT_COLLECTION, "ttf", "font/ttf", R.string.conversion_target_ttc_unpack, R.string.conversion_target_ttc_unpack_sub, producesBundleDirectory = true),

        // Torrent & Checksum
        ConversionTargetDescriptor(TORRENT_MAGNET, ConversionDomain.TORRENT_AND_CHECKSUM, "magnet.txt", "text/plain", R.string.conversion_target_magnet, R.string.conversion_target_magnet_sub),
        ConversionTargetDescriptor(MAGNET_TORRENT, ConversionDomain.TORRENT_AND_CHECKSUM, "torrent", "application/x-bittorrent", R.string.conversion_target_torrent_stub, R.string.conversion_target_torrent_stub_sub),
        ConversionTargetDescriptor(CHECKSUM_SFV, ConversionDomain.TORRENT_AND_CHECKSUM, "sfv", "text/plain", R.string.conversion_target_sfv, R.string.conversion_target_sfv_sub),
        ConversionTargetDescriptor(CHECKSUM_MD5, ConversionDomain.TORRENT_AND_CHECKSUM, "md5", "text/plain", R.string.conversion_target_md5, R.string.conversion_target_md5_sub),
        ConversionTargetDescriptor(CHECKSUM_SHA256, ConversionDomain.TORRENT_AND_CHECKSUM, "sha256", "text/plain", R.string.conversion_target_sha256, R.string.conversion_target_sha256_sub),

        // Color LUTs
        ConversionTargetDescriptor(LUT_CUBE, ConversionDomain.COLOR_LUT, "cube", "text/plain", R.string.conversion_target_cube, R.string.conversion_target_cube_sub),
        ConversionTargetDescriptor(LUT_3DL, ConversionDomain.COLOR_LUT, "3dl", "text/plain", R.string.conversion_target_3dl, R.string.conversion_target_3dl_sub),
        ConversionTargetDescriptor(LUT_HALD_CLUT, ConversionDomain.COLOR_LUT, "png", "image/png", R.string.conversion_target_hald_clut, R.string.conversion_target_hald_clut_sub),

        // PKI Certificates
        ConversionTargetDescriptor(PKI_PEM, ConversionDomain.PKI_CERTIFICATE, "pem", "application/x-pem-file", R.string.conversion_target_pem, R.string.conversion_target_pem_sub),
        ConversionTargetDescriptor(PKI_DER, ConversionDomain.PKI_CERTIFICATE, "der", "application/pkix-cert", R.string.conversion_target_der, R.string.conversion_target_der_sub),
        ConversionTargetDescriptor(PKI_P12, ConversionDomain.PKI_CERTIFICATE, "p12", "application/x-pkcs12", R.string.conversion_target_p12, R.string.conversion_target_p12_sub, supportedOptions = setOf(ConversionOptionKind.PKI_PASSPHRASE)),

        // PIM (vCard / iCal)
        ConversionTargetDescriptor(PIM_CSV, ConversionDomain.CONTACT_CALENDAR, "csv", "text/csv", R.string.conversion_target_csv, R.string.conversion_target_csv_sub),
        ConversionTargetDescriptor(PIM_JSON, ConversionDomain.CONTACT_CALENDAR, "json", "application/json", R.string.conversion_target_json, R.string.conversion_target_json_sub),
        ConversionTargetDescriptor(PIM_VCF, ConversionDomain.CONTACT_CALENDAR, "vcf", "text/vcard", R.string.conversion_target_vcf, R.string.conversion_target_vcf_sub),
        ConversionTargetDescriptor(PIM_ICS, ConversionDomain.CONTACT_CALENDAR, "ics", "text/calendar", R.string.conversion_target_ics, R.string.conversion_target_ics_sub),

        // SMS, MMS, RCS & Call Log SyncTech Backups
        ConversionTargetDescriptor(TELEPHONY_PDF, ConversionDomain.TELEPHONY_BACKUP, "pdf", "application/pdf", R.string.conversion_target_telephony_pdf, R.string.conversion_target_telephony_pdf_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION)),
        ConversionTargetDescriptor(TELEPHONY_HTML, ConversionDomain.TELEPHONY_BACKUP, "html", "text/html", R.string.conversion_target_telephony_html, R.string.conversion_target_telephony_html_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION)),
        ConversionTargetDescriptor(TELEPHONY_CSV, ConversionDomain.TELEPHONY_BACKUP, "csv", "text/csv", R.string.conversion_target_telephony_csv, R.string.conversion_target_telephony_csv_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION)),
        ConversionTargetDescriptor(TELEPHONY_JSON, ConversionDomain.TELEPHONY_BACKUP, "json", "application/json", R.string.conversion_target_telephony_json, R.string.conversion_target_telephony_json_sub, supportedOptions = setOf(ConversionOptionKind.ARCHIVE_ENCRYPTION))
    ).associateBy { it.id }

    fun targetById(targetId: String): ConversionTargetDescriptor? = ALL_TARGETS[targetId]

    /**
     * Resolves valid conversion targets for [sources], respecting `hiddenFeatureIds` and rejecting
     * heterogeneous multi-select batches so callers never show mismatched actions.
     */
    fun resolveTargets(
        sources: List<ConversionSourceRef>,
        settings: AppSettings = AppSettings()
    ): List<ConversionTargetDescriptor> {
        if (sources.isEmpty()) return emptyList()
        val families = sources.map { classifyFamily(it) }
        if (families.any { it == null }) return emptyList()

        val unifiedFamily = families.first()!!
        val allCompatible = families.all { f ->
            f == unifiedFamily ||
                (f in setOf(SourceFamily.IMAGE, SourceFamily.RAW_PHOTO) &&
                    unifiedFamily in setOf(SourceFamily.IMAGE, SourceFamily.RAW_PHOTO))
        }
        if (!allCompatible) return emptyList()

        val candidateIds = LinkedHashSet<String>()
        val singleExt = if (sources.size == 1) sources.first().compoundExtension else null

        when (unifiedFamily) {
            SourceFamily.IMAGE, SourceFamily.RAW_PHOTO -> {
                candidateIds += listOf(IMG_JPG, IMG_PNG, IMG_WEBP, IMG_AVIF, IMG_PDF, IMG_PSD, DOC_DOCX, DOC_XLSX, ICON_ICO, ICON_ICNS)
                if (singleExt == "png") candidateIds += LUT_CUBE
            }
            SourceFamily.LAYER_PROJECT -> {
                candidateIds += listOf(IMG_PNG, IMG_WEBP, IMG_JPG, IMG_PDF, IMG_PSD)
            }
            SourceFamily.VECTOR_SVG -> {
                candidateIds += listOf(SVG_VECTOR_PDF, IMG_PNG, IMG_WEBP, ICON_ICO, ICON_ICNS)
            }
            SourceFamily.ICON -> {
                candidateIds += listOf(ICON_PNG, IMG_WEBP, ICON_ICO, ICON_ICNS)
            }
            SourceFamily.VIDEO -> {
                candidateIds += listOf(VID_GIF, VID_WEBP, VID_MP4_REMUX, VID_MP3, VID_FLAC, VID_WAV, VID_M4A, VID_OPUS)
            }
            SourceFamily.AUDIO -> {
                candidateIds += listOf(AUD_MP3, AUD_M4A, AUD_OPUS, AUD_WAV, AUD_FLAC)
            }
            SourceFamily.RICH_DOC -> {
                candidateIds += listOf(DOC_EPUB3, DOC_PDF, DOC_PDFA2B, DOC_DOCX, DOC_MD, DOC_HTML, DOC_TXT)
                val neuralM4bExts = setOf("epub", "mobi", "azw", "azw3", "fb2", "fb2.zip", "pdf", "docx", "odt", "md", "markdown", "html", "htm", "txt")
                if (singleExt == null || singleExt in neuralM4bExts) {
                    candidateIds += DOC_NEURAL_M4B
                }
                if (singleExt == "pdf") {
                    candidateIds += listOf(DOC_PPTX, DOC_XLSX, DOC_LONG_JPG, DOC_LONG_PNG, DOC_LONG_WEBP, COMIC_CBZ)
                }
                if (singleExt == "txt") {
                    candidateIds += listOf(SUB_SRT, SUB_VTT)
                }
            }
            SourceFamily.EMAIL -> {
                candidateIds += listOf(EML_PDF, EML_HTML, EML_TXT)
            }
            SourceFamily.SLIDES -> {
                candidateIds += listOf(SLIDE_PDF, SLIDE_PNG_DECK, SLIDE_NOTES_MD)
            }
            SourceFamily.IWORK -> {
                candidateIds += listOf(IWORK_PREVIEW_PDF, IWORK_MEDIA_BUNDLE)
            }
            SourceFamily.COMIC, SourceFamily.COMIC_FOLDER -> {
                candidateIds += COMIC_CBZ
            }
            SourceFamily.ARCHIVE -> {
                candidateIds += listOf(ARCH_ZIP, ARCH_7Z, ARCH_TAR_ZST)
            }
            SourceFamily.TIMED_TEXT -> {
                candidateIds += listOf(SUB_SRT, SUB_VTT, SUB_ASS, SUB_LRC, SUB_WHISPER_JSON, SUB_SMIL, SUB_TXT)
            }
            SourceFamily.PLAYLIST -> {
                candidateIds += listOf(PL_M3U8, PL_PLS, PL_XSPF)
            }
            SourceFamily.STRUCTURED_DATA -> {
                candidateIds += listOf(DATA_CSV, DATA_TSV, DATA_JSON, DATA_JSONL, DATA_YAML, DATA_TOML, DATA_XML, DATA_XLSX, DATA_SQLITE)
                if (singleExt == "csv" || singleExt == "json") {
                    candidateIds += listOf(PIM_VCF, PIM_ICS)
                }
                if (singleExt == "json") {
                    candidateIds += listOf(SUB_SRT, SUB_VTT, SUB_LRC)
                }
            }
            SourceFamily.SQLITE -> {
                candidateIds += listOf(SQLITE_SQL_DUMP, SQLITE_CSV, SQLITE_JSON, SQLITE_XLSX)
            }
            SourceFamily.FONT_SFNT -> {
                candidateIds += FONT_WOFF
            }
            SourceFamily.FONT_WOFF -> {
                candidateIds += FONT_TTF
            }
            SourceFamily.FONT_TTC -> {
                candidateIds += FONT_TTC_UNPACK
            }
            SourceFamily.TORRENT -> {
                candidateIds += listOf(TORRENT_MAGNET, CHECKSUM_SFV, CHECKSUM_MD5, CHECKSUM_SHA256)
            }
            SourceFamily.MAGNET -> {
                candidateIds += MAGNET_TORRENT
            }
            SourceFamily.LUT -> {
                candidateIds += listOf(LUT_CUBE, LUT_3DL, LUT_HALD_CLUT)
            }
            SourceFamily.PKI -> {
                candidateIds += listOf(PKI_PEM, PKI_DER, PKI_P12)
            }
            SourceFamily.VCF, SourceFamily.ICS -> {
                candidateIds += listOf(PIM_CSV, PIM_JSON)
            }
            SourceFamily.TELEPHONY_BACKUP -> {
                candidateIds += listOf(TELEPHONY_PDF, TELEPHONY_HTML, TELEPHONY_CSV, TELEPHONY_JSON)
            }
        }

        // Remove redundant same-extension target for single files (except remux/repack/LUT/CBZ)
        val filteredIds = candidateIds.filter { id ->
            val target = ALL_TARGETS[id] ?: return@filter false
            if (singleExt == null) return@filter true
            when (id) {
                VID_MP4_REMUX, COMIC_CBZ, ARCH_ZIP, ARCH_7Z, ARCH_TAR_ZST, DOC_PDFA2B,
                IMG_PDF -> true
                else -> !target.outputExtension.equals(singleExt, ignoreCase = true)
            }
        }

        // Append universal checksum sidecar targets for single non-directory files when File Explorer is visible
        val finalIds = LinkedHashSet<String>(filteredIds)
        if (sources.all { !it.isDirectory } && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
            if (unifiedFamily == SourceFamily.ARCHIVE || unifiedFamily == SourceFamily.RAW_PHOTO) {
                finalIds += listOf(CHECKSUM_SFV, CHECKSUM_MD5, CHECKSUM_SHA256)
            }
        }

        return finalIds.mapNotNull { id ->
            ALL_TARGETS[id]?.takeIf { target -> target.isVisible(settings) }
        }
    }

    private fun classifyFamily(source: ConversionSourceRef): SourceFamily? {
        if (source.isDirectory) return SourceFamily.COMIC_FOLDER
        val ext = source.compoundExtension
        if (com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules.isTelephonyBackupFileName(source.displayName)) {
            return SourceFamily.TELEPHONY_BACKUP
        }
        return when {
            ext in RAW_EXTS -> SourceFamily.RAW_PHOTO
            ext in LAYER_PROJECT_EXTS -> SourceFamily.LAYER_PROJECT
            ext in SVG_EXTS -> SourceFamily.VECTOR_SVG
            ext in ICON_EXTS -> SourceFamily.ICON
            ext in IMAGE_EXTS -> SourceFamily.IMAGE
            ext in VIDEO_EXTS -> SourceFamily.VIDEO
            ext in AUDIO_EXTS || ext in SYNTH_TRACKER_MIDI_EXTS -> SourceFamily.AUDIO
            ext in EMAIL_EXTS -> SourceFamily.EMAIL
            ext in SLIDES_EXTS -> SourceFamily.SLIDES
            ext in IWORK_EXTS -> SourceFamily.IWORK
            ext in COMIC_EXTS -> SourceFamily.COMIC
            ext in ARCHIVE_EXTS -> SourceFamily.ARCHIVE
            ext in SUBTITLE_PRIMARY_EXTS -> SourceFamily.TIMED_TEXT
            ext in PLAYLIST_EXTS -> SourceFamily.PLAYLIST
            ext in SQLITE_EXTS -> SourceFamily.SQLITE
            ext in DATA_EXTS -> SourceFamily.STRUCTURED_DATA
            ext in RICH_DOC_EXTS -> SourceFamily.RICH_DOC
            ext in FONT_COLLECTION_EXTS -> SourceFamily.FONT_TTC
            ext in FONT_WEB_EXTS -> SourceFamily.FONT_WOFF
            ext in FONT_SFNT_EXTS -> SourceFamily.FONT_SFNT
            ext in TORRENT_EXTS -> SourceFamily.TORRENT
            ext in MAGNET_EXTS -> SourceFamily.MAGNET
            ext in LUT_EXTS -> SourceFamily.LUT
            ext in PKI_EXTS -> SourceFamily.PKI
            ext == "vcf" -> SourceFamily.VCF
            ext == "ics" -> SourceFamily.ICS
            source.mimeType.startsWith("image/") -> SourceFamily.IMAGE
            source.mimeType.startsWith("video/") -> SourceFamily.VIDEO
            source.mimeType.startsWith("audio/") -> SourceFamily.AUDIO
            else -> null
        }
    }

    fun canConvert(
        sources: List<ConversionSourceRef>,
        settings: AppSettings = AppSettings()
    ): Boolean = resolveTargets(sources, settings).isNotEmpty()

    fun fromExplorerNode(node: ExplorerNode): ConversionSourceRef = ConversionSourceRef(
        mountId = node.mountId,
        path = node.path,
        uriString = node.uriString,
        displayName = node.name,
        mimeType = node.mimeType,
        sizeBytes = node.sizeBytes,
        isDirectory = node.isDirectory
    )

    fun fromGalleryMediaItem(item: GalleryMediaItem): ConversionSourceRef = ConversionSourceRef(
        mountId = null,
        path = if (item.uri.scheme == "file") item.uri.path else null,
        uriString = item.uri.toString(),
        displayName = item.displayName,
        mimeType = item.mimeType,
        sizeBytes = item.sizeBytes,
        isDirectory = false
    )

    fun fromGalleryFolder(folder: GalleryFolder, resolvedFolderPath: String? = null): ConversionSourceRef =
        ConversionSourceRef(
            mountId = null,
            path = resolvedFolderPath?.takeIf { it.isNotBlank() }
                ?: folder.relativePath.takeIf { it.startsWith("/") },
            uriString = if (!resolvedFolderPath.isNullOrBlank()) {
                "file://$resolvedFolderPath"
            } else {
                folder.coverUri.toString()
            },
            displayName = folder.displayName,
            mimeType = "inode/directory",
            sizeBytes = 0L,
            isDirectory = true
        )

    fun fromIncomingShare(batch: IncomingShareBatch): List<ConversionSourceRef> =
        batch.items.map { item ->
            ConversionSourceRef(
                mountId = null,
                path = item.stagedFile?.absolutePath,
                uriString = item.stagedUri.toString(),
                displayName = item.displayName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                isDirectory = false
            )
        }
}
