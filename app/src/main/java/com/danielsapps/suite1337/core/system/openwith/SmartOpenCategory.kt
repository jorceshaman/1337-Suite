package com.danielsapps.suite1337.core.system.openwith

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale

enum class SmartOpenTimerMode(@param:StringRes @get:StringRes val labelRes: Int) {
    COUNTDOWN(R.string.smart_open_timer_mode_countdown),
    INSTANT(R.string.smart_open_timer_mode_instant),
    MANUAL(R.string.smart_open_timer_mode_manual);

    companion object {
        fun fromName(raw: String?): SmartOpenTimerMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: COUNTDOWN
    }
}

enum class SmartOpenPopupLayout(@param:StringRes @get:StringRes val labelRes: Int) {
    GRID(R.string.smart_open_layout_grid),
    DETAILED_LIST(R.string.smart_open_layout_list),
    ICON_ONLY(R.string.smart_open_layout_icon_only);

    companion object {
        fun fromName(raw: String?): SmartOpenPopupLayout =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: GRID
    }
}

enum class SmartOpenSortOrder(@param:StringRes @get:StringRes val labelRes: Int) {
    PINNED_MOST_USED(R.string.smart_open_sort_most_used),
    PINNED_AZ(R.string.smart_open_sort_az),
    MANUAL_ORDER(R.string.smart_open_sort_manual);

    companion object {
        fun fromName(raw: String?): SmartOpenSortOrder =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PINNED_MOST_USED
    }
}

enum class TempOverrideMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    val maxOpens: Int? = null,
    val durationMs: Long? = null
) {
    JUST_ONCE(R.string.smart_open_override_just_once),
    NEXT_5_OPENS(R.string.smart_open_override_next_5, maxOpens = 5),
    MINUTES_15(R.string.smart_open_override_15_min, durationMs = 15L * 60_000L),
    HOUR_1(R.string.smart_open_override_1_hour, durationMs = 60L * 60_000L);

    companion object {
        fun fromName(raw: String?): TempOverrideMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: JUST_ONCE
    }
}

enum class DomainRuleAction(@param:StringRes @get:StringRes val labelRes: Int) {
    AUTO_OPEN(R.string.smart_open_rule_action_auto_open),
    PRE_SELECT_COUNTDOWN(R.string.smart_open_rule_action_preselect);

    companion object {
        fun fromName(raw: String?): DomainRuleAction =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PRE_SELECT_COUNTDOWN
    }
}

/**
 * Canonical 11 Smart Open With categories mapped 1:1 to disabled-by-default
 * `<activity-alias>` entries in `AndroidManifest.xml`.
 */
enum class SmartOpenCategory(
    val id: String,
    val aliasClassName: String,
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int,
    val mimeTypes: List<String>,
    val schemes: List<String>,
    val probeSpecs: List<Pair<String, String?>>
) {
    BROWSER(
        id = "browser",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenBrowserAlias",
        titleRes = R.string.smart_open_cat_browser_title,
        subtitleRes = R.string.smart_open_cat_browser_sub,
        mimeTypes = emptyList(),
        schemes = listOf("http", "https"),
        probeSpecs = listOf("https://example.com/" to null)
    ),
    PDF(
        id = "pdf",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenPdfAlias",
        titleRes = R.string.smart_open_cat_pdf_title,
        subtitleRes = R.string.smart_open_cat_pdf_sub,
        mimeTypes = listOf("application/pdf"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf("content://com.danielsapps.suite1337.fileprovider/probe.pdf" to "application/pdf")
    ),
    IMAGE(
        id = "image",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenImageAlias",
        titleRes = R.string.smart_open_cat_image_title,
        subtitleRes = R.string.smart_open_cat_image_sub,
        mimeTypes = listOf("image/*"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf("content://com.danielsapps.suite1337.fileprovider/probe.jpg" to "image/jpeg")
    ),
    VIDEO(
        id = "video",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenVideoAlias",
        titleRes = R.string.smart_open_cat_video_title,
        subtitleRes = R.string.smart_open_cat_video_sub,
        mimeTypes = listOf("video/*"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf("content://com.danielsapps.suite1337.fileprovider/probe.mp4" to "video/mp4")
    ),
    AUDIO(
        id = "audio",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenAudioAlias",
        titleRes = R.string.smart_open_cat_audio_title,
        subtitleRes = R.string.smart_open_cat_audio_sub,
        mimeTypes = listOf("audio/*", "application/ogg", "application/flac"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.mp3" to "audio/mpeg",
            "content://com.danielsapps.suite1337.fileprovider/probe.ogg" to "application/ogg",
            "content://com.danielsapps.suite1337.fileprovider/probe.flac" to "application/flac"
        )
    ),
    TEXT_CODE(
        id = "text_code",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenTextCodeAlias",
        titleRes = R.string.smart_open_cat_text_code_title,
        subtitleRes = R.string.smart_open_cat_text_code_sub,
        mimeTypes = listOf("text/plain", "text/markdown", "text/xml", "application/xml", "application/json"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.txt" to "text/plain",
            "content://com.danielsapps.suite1337.fileprovider/probe.md" to "text/markdown",
            "content://com.danielsapps.suite1337.fileprovider/probe.json" to "application/json"
        )
    ),
    EBOOK_COMIC(
        id = "ebook_comic",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenEbookComicAlias",
        titleRes = R.string.smart_open_cat_ebook_comic_title,
        subtitleRes = R.string.smart_open_cat_ebook_comic_sub,
        mimeTypes = listOf(
            "application/epub+zip",
            "application/vnd.comicbook+zip",
            "application/vnd.comicbook-rar",
            "application/x-cbz",
            "application/x-cbr",
            "application/x-mobipocket-ebook",
            "application/x-fictionbook+xml"
        ),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.epub" to "application/epub+zip",
            "content://com.danielsapps.suite1337.fileprovider/probe.cbz" to "application/vnd.comicbook+zip"
        )
    ),
    ARCHIVE(
        id = "archive",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenArchiveAlias",
        titleRes = R.string.smart_open_cat_archive_title,
        subtitleRes = R.string.smart_open_cat_archive_sub,
        mimeTypes = listOf(
            "application/zip",
            "application/x-7z-compressed",
            "application/vnd.rar",
            "application/x-rar-compressed",
            "application/x-tar",
            "application/gzip"
        ),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.zip" to "application/zip",
            "content://com.danielsapps.suite1337.fileprovider/probe.7z" to "application/x-7z-compressed"
        )
    ),
    CALENDAR_VCARD(
        id = "calendar_vcard",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenCalendarVcardAlias",
        titleRes = R.string.smart_open_cat_calendar_vcard_title,
        subtitleRes = R.string.smart_open_cat_calendar_vcard_sub,
        mimeTypes = listOf("text/calendar", "text/x-vcalendar", "text/x-vcard"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.ics" to "text/calendar",
            "content://com.danielsapps.suite1337.fileprovider/probe.vcf" to "text/x-vcard"
        )
    ),
    MAIL_GEO_TEL(
        id = "mail_geo_tel",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenMailGeoTelAlias",
        titleRes = R.string.smart_open_cat_mail_geo_tel_title,
        subtitleRes = R.string.smart_open_cat_mail_geo_tel_sub,
        mimeTypes = emptyList(),
        schemes = listOf("mailto", "geo", "tel"),
        probeSpecs = listOf(
            "mailto:user@example.com" to null,
            "geo:0,0?q=example" to null,
            "tel:+15550100" to null
        )
    ),
    APK(
        id = "apk",
        aliasClassName = "com.danielsapps.suite1337.openwith.SmartOpenApkAlias",
        titleRes = R.string.smart_open_cat_apk_title,
        subtitleRes = R.string.smart_open_cat_apk_sub,
        mimeTypes = listOf("application/vnd.android.package-archive"),
        schemes = listOf("content", "file"),
        probeSpecs = listOf(
            "content://com.danielsapps.suite1337.fileprovider/probe.apk" to "application/vnd.android.package-archive"
        )
    );

    companion object {
        val ALL_ALIAS_CLASS_NAMES: Set<String> = entries.mapTo(LinkedHashSet()) { it.aliasClassName }

        fun fromId(raw: String?): SmartOpenCategory? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }

        fun fromAliasClassName(className: String?): SmartOpenCategory? {
            val clean = className?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return entries.firstOrNull {
                it.aliasClassName == clean || it.aliasClassName.substringAfterLast('.') == clean.substringAfterLast('.')
            }
        }

        fun resolveForIncoming(
            aliasClassName: String?,
            scheme: String?,
            mimeType: String?,
            fileName: String? = null
        ): SmartOpenCategory {
            fromAliasClassName(aliasClassName)?.let { return it }
            val sch = scheme?.trim()?.lowercase(Locale.US).orEmpty()
            if (sch == "http" || sch == "https") return BROWSER
            if (sch == "mailto" || sch == "geo" || sch == "tel") return MAIL_GEO_TEL

            val mime = mimeType?.trim()?.substringBefore(';')?.lowercase(Locale.US).orEmpty()
            when {
                mime == "application/pdf" -> return PDF
                mime.startsWith("image/") -> return IMAGE
                mime.startsWith("video/") -> return VIDEO
                mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/flac" -> return AUDIO
                mime == "application/vnd.android.package-archive" -> return APK
                mime in EBOOK_COMIC.mimeTypes -> return EBOOK_COMIC
                mime in ARCHIVE.mimeTypes -> return ARCHIVE
                mime in CALENDAR_VCARD.mimeTypes -> return CALENDAR_VCARD
                mime in TEXT_CODE.mimeTypes || mime.startsWith("text/") -> return TEXT_CODE
            }

            val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
            return when (ext) {
                "pdf" -> PDF
                "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "jxl", "bmp", "tif", "tiff", "dng", "svg" -> IMAGE
                "mp4", "mkv", "mov", "webm", "avi", "m4v", "ts", "flv", "wmv" -> VIDEO
                "mp3", "flac", "ogg", "opus", "m4a", "wav", "aac", "wma", "mid", "midi", "mod", "xm", "it", "s3m" -> AUDIO
                "epub", "cbz", "cbr", "cb7", "cbt", "mobi", "azw", "azw3", "fb2" -> EBOOK_COMIC
                "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst" -> ARCHIVE
                "ics", "vcs", "vcf" -> CALENDAR_VCARD
                "apk", "apks", "xapk", "apkm" -> APK
                "html", "htm", "xhtml" -> BROWSER
                else -> TEXT_CODE
            }
        }
    }
}

/**
 * Direct built-in `1337 Suite` targets injected into the Smart Open With chooser
 * while excluding self-routing `SmartOpen*Alias` components.
 */
enum class SmartOpenInternalTargetId(
    val id: String,
    val categories: Set<SmartOpenCategory>,
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    PDF_VIEWER(
        id = "pdf_viewer",
        categories = setOf(SmartOpenCategory.PDF),
        titleRes = R.string.smart_open_internal_pdf_title,
        subtitleRes = R.string.smart_open_internal_pdf_sub
    ),
    MEDIA_VIEWER(
        id = "media_viewer",
        categories = setOf(SmartOpenCategory.IMAGE, SmartOpenCategory.VIDEO),
        titleRes = R.string.smart_open_internal_media_title,
        subtitleRes = R.string.smart_open_internal_media_sub
    ),
    QUICK_CROP(
        id = "quick_crop",
        categories = setOf(SmartOpenCategory.IMAGE),
        titleRes = R.string.smart_open_internal_crop_title,
        subtitleRes = R.string.smart_open_internal_crop_sub
    ),
    MUSIC_PLAYER(
        id = "music_player",
        categories = setOf(SmartOpenCategory.AUDIO),
        titleRes = R.string.smart_open_internal_music_title,
        subtitleRes = R.string.smart_open_internal_music_sub
    ),
    TEXT_CODE_EDITOR(
        id = "text_code_editor",
        categories = setOf(SmartOpenCategory.TEXT_CODE),
        titleRes = R.string.smart_open_internal_text_title,
        subtitleRes = R.string.smart_open_internal_text_sub
    ),
    EBOOK_COMIC_READER(
        id = "ebook_comic_reader",
        categories = setOf(SmartOpenCategory.EBOOK_COMIC),
        titleRes = R.string.smart_open_internal_ebook_title,
        subtitleRes = R.string.smart_open_internal_ebook_sub
    ),
    ARCHIVE_BROWSER(
        id = "archive_browser",
        categories = setOf(SmartOpenCategory.ARCHIVE),
        titleRes = R.string.smart_open_internal_archive_title,
        subtitleRes = R.string.smart_open_internal_archive_sub
    ),
    APK_INSPECTOR(
        id = "apk_inspector",
        categories = setOf(SmartOpenCategory.APK),
        titleRes = R.string.smart_open_internal_apk_title,
        subtitleRes = R.string.smart_open_internal_apk_sub
    );

    val targetKey: String get() = "$TARGET_KEY_PREFIX$id"

    fun isVisibleFor(settings: AppSettings): Boolean = when (this) {
        PDF_VIEWER -> settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)
        MEDIA_VIEWER -> true
        QUICK_CROP -> settings.isFeatureVisible(AppFeature.CROP_ROTATE_ASPECT)
        MUSIC_PLAYER -> settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) ||
            settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER) ||
            settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY)
        TEXT_CODE_EDITOR -> settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)
        EBOOK_COMIC_READER -> settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)
        ARCHIVE_BROWSER -> settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
            settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)
        APK_INSPECTOR -> settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR) ||
            settings.isFeatureVisible(AppFeature.APP_MANAGER)
    }

    companion object {
        const val TARGET_KEY_PREFIX = "suite1337://internal/"

        fun fromId(raw: String?): SmartOpenInternalTargetId? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }

        fun fromTargetKey(targetKey: String?): SmartOpenInternalTargetId? {
            val clean = targetKey?.trim().orEmpty()
            if (!clean.startsWith(TARGET_KEY_PREFIX)) return null
            return fromId(clean.removePrefix(TARGET_KEY_PREFIX))
        }

        fun forCategory(category: SmartOpenCategory, settings: AppSettings): List<SmartOpenInternalTargetId> =
            entries.filter { category in it.categories && it.isVisibleFor(settings) }
    }
}

data class SmartOpenGlobalDefaults(
    val timerMode: SmartOpenTimerMode = SmartOpenTimerMode.COUNTDOWN,
    val countdownSeconds: Int = DEFAULT_COUNTDOWN_SECONDS,
    val hideCountdownBar: Boolean = false,
    val layout: SmartOpenPopupLayout = SmartOpenPopupLayout.GRID,
    val columns: Int = DEFAULT_COLUMNS,
    val sortOrder: SmartOpenSortOrder = SmartOpenSortOrder.PINNED_MOST_USED,
    val disablePopupAnimation: Boolean = false
) {
    fun normalized(): SmartOpenGlobalDefaults = copy(
        countdownSeconds = countdownSeconds.coerceIn(0, MAX_COUNTDOWN_SECONDS),
        columns = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS)
    )

    companion object {
        const val DEFAULT_COUNTDOWN_SECONDS = 5
        const val MAX_COUNTDOWN_SECONDS = 30
        const val MIN_COLUMNS = 3
        const val MAX_COLUMNS = 6
        const val DEFAULT_COLUMNS = 4
    }
}

data class SmartOpenCategoryConfig(
    val enabled: Boolean = false,
    val starredTargetKey: String? = null,
    val useGlobalDefaults: Boolean = true,
    val timerMode: SmartOpenTimerMode? = null,
    val countdownSeconds: Int? = null,
    val hideCountdownBar: Boolean? = null,
    val layout: SmartOpenPopupLayout? = null,
    val columns: Int? = null,
    val sortOrder: SmartOpenSortOrder? = null,
    val disablePopupAnimation: Boolean? = null,
    val hiddenTargetKeys: Set<String> = emptySet(),
    val manualOrderKeys: List<String> = emptyList(),
    val usageCounts: Map<String, Int> = emptyMap()
)

data class SmartOpenEffectiveCategoryPolicy(
    val category: SmartOpenCategory,
    val enabled: Boolean,
    val starredTargetKey: String?,
    val timerMode: SmartOpenTimerMode,
    val countdownSeconds: Int,
    val hideCountdownBar: Boolean,
    val layout: SmartOpenPopupLayout,
    val columns: Int,
    val sortOrder: SmartOpenSortOrder,
    val disablePopupAnimation: Boolean,
    val hiddenTargetKeys: Set<String>,
    val manualOrderKeys: List<String>,
    val usageCounts: Map<String, Int>
)

data class SmartOpenDomainRule(
    val id: String,
    val hostPattern: String,
    val pathPrefix: String = "",
    val targetKey: String,
    val targetLabel: String = "",
    val action: DomainRuleAction = DomainRuleAction.PRE_SELECT_COUNTDOWN,
    val enabled: Boolean = true
)

data class SmartOpenTempOverride(
    val categoryId: String,
    val targetKey: String,
    val targetLabel: String = "",
    val mode: TempOverrideMode,
    val remainingOpens: Int? = null,
    val expiresAtEpochMs: Long? = null
)

data class SmartOpenTrackingCleanerConfig(
    val enabled: Boolean = false,
    val customKeys: Set<String> = emptySet()
)

data class SmartOpenConfig(
    val globalDefaults: SmartOpenGlobalDefaults = SmartOpenGlobalDefaults(),
    val categories: Map<String, SmartOpenCategoryConfig> = emptyMap(),
    val domainRules: List<SmartOpenDomainRule> = emptyList(),
    val trackingCleaner: SmartOpenTrackingCleanerConfig = SmartOpenTrackingCleanerConfig(),
    val activeOverrides: Map<String, SmartOpenTempOverride> = emptyMap()
) {
    fun categoryConfig(category: SmartOpenCategory): SmartOpenCategoryConfig =
        categories[category.id] ?: SmartOpenCategoryConfig()

    fun enabledCategories(): Set<SmartOpenCategory> =
        SmartOpenCategory.entries.filterTo(LinkedHashSet()) { categoryConfig(it).enabled }

    fun effectivePolicyFor(category: SmartOpenCategory): SmartOpenEffectiveCategoryPolicy {
        val defaults = globalDefaults.normalized()
        val cfg = categoryConfig(category)
        val useGlobal = cfg.useGlobalDefaults
        val timerMode = if (useGlobal) defaults.timerMode else (cfg.timerMode ?: defaults.timerMode)
        val countdownSec = (if (useGlobal) defaults.countdownSeconds else (cfg.countdownSeconds ?: defaults.countdownSeconds))
            .coerceIn(0, SmartOpenGlobalDefaults.MAX_COUNTDOWN_SECONDS)
        return SmartOpenEffectiveCategoryPolicy(
            category = category,
            enabled = cfg.enabled,
            starredTargetKey = cfg.starredTargetKey?.takeIf { it.isNotBlank() },
            timerMode = if (timerMode == SmartOpenTimerMode.COUNTDOWN && countdownSec == 0) {
                SmartOpenTimerMode.INSTANT
            } else {
                timerMode
            },
            countdownSeconds = countdownSec,
            hideCountdownBar = if (useGlobal) defaults.hideCountdownBar else (cfg.hideCountdownBar ?: defaults.hideCountdownBar),
            layout = if (useGlobal) defaults.layout else (cfg.layout ?: defaults.layout),
            columns = (if (useGlobal) defaults.columns else (cfg.columns ?: defaults.columns))
                .coerceIn(SmartOpenGlobalDefaults.MIN_COLUMNS, SmartOpenGlobalDefaults.MAX_COLUMNS),
            sortOrder = if (useGlobal) defaults.sortOrder else (cfg.sortOrder ?: defaults.sortOrder),
            disablePopupAnimation = if (useGlobal) defaults.disablePopupAnimation else (cfg.disablePopupAnimation ?: defaults.disablePopupAnimation),
            hiddenTargetKeys = cfg.hiddenTargetKeys,
            manualOrderKeys = cfg.manualOrderKeys,
            usageCounts = cfg.usageCounts
        )
    }
}
