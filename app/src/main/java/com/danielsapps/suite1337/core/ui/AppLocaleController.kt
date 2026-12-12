package com.danielsapps.suite1337.core.ui

import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.danielsapps.suite1337.R
import java.util.Locale

data class AppLocaleOption(
    val tag: String,
    val label: UiText,
    val englishName: String,
    val aliases: List<String> = emptyList(),
    val isRtl: Boolean = false
)

/**
 * Per-app language controller backed by `AppCompatDelegate.setApplicationLocales` (API 29–37),
 * exposing all 59 Google ML Kit languages (with Simplified/Traditional Chinese split and legacy
 * Android alias normalization) plus debug-only pseudolocales (`en-XA` / `ar-XB`).
 */
object AppLocaleController {

    private val CORE_LANGUAGE_OPTIONS: List<AppLocaleOption> = listOf(
        AppLocaleOption("en", UiText.DynamicString("English"), "English", listOf("en-US", "en-GB")),
        AppLocaleOption("af", UiText.DynamicString("Afrikaans"), "Afrikaans", listOf("values-af")),
        AppLocaleOption("ar", UiText.DynamicString("العربية"), "Arabic", listOf("values-ar"), isRtl = true),
        AppLocaleOption("be", UiText.DynamicString("Беларуская"), "Belarusian", listOf("values-be")),
        AppLocaleOption("bg", UiText.DynamicString("Български"), "Bulgarian", listOf("values-bg")),
        AppLocaleOption("bn", UiText.DynamicString("বাংলা"), "Bengali", listOf("values-bn")),
        AppLocaleOption("ca", UiText.DynamicString("Català"), "Catalan", listOf("values-ca")),
        AppLocaleOption("cs", UiText.DynamicString("Čeština"), "Czech", listOf("values-cs")),
        AppLocaleOption("cy", UiText.DynamicString("Cymraeg"), "Welsh", listOf("values-cy")),
        AppLocaleOption("da", UiText.DynamicString("Dansk"), "Danish", listOf("values-da")),
        AppLocaleOption("de", UiText.DynamicString("Deutsch"), "German", listOf("values-de")),
        AppLocaleOption("el", UiText.DynamicString("Ελληνικά"), "Greek", listOf("values-el")),
        AppLocaleOption("eo", UiText.DynamicString("Esperanto"), "Esperanto", listOf("values-eo")),
        AppLocaleOption("es", UiText.DynamicString("Español"), "Spanish", listOf("values-es")),
        AppLocaleOption("et", UiText.DynamicString("Eesti"), "Estonian", listOf("values-et")),
        AppLocaleOption("fa", UiText.DynamicString("فارسی"), "Persian", listOf("farsi", "values-fa"), isRtl = true),
        AppLocaleOption("fi", UiText.DynamicString("Suomi"), "Finnish", listOf("values-fi")),
        AppLocaleOption("fil", UiText.DynamicString("Filipino"), "Filipino", listOf("tl", "tagalog", "values-tl", "values-b+fil")),
        AppLocaleOption("fr", UiText.DynamicString("Français"), "French", listOf("values-fr")),
        AppLocaleOption("ga", UiText.DynamicString("Gaeilge"), "Irish", listOf("values-ga")),
        AppLocaleOption("gl", UiText.DynamicString("Galego"), "Galician", listOf("values-gl")),
        AppLocaleOption("gu", UiText.DynamicString("ગુજરાતી"), "Gujarati", listOf("values-gu")),
        AppLocaleOption("he", UiText.DynamicString("עברית"), "Hebrew", listOf("iw", "values-iw"), isRtl = true),
        AppLocaleOption("hi", UiText.DynamicString("हिन्दी"), "Hindi", listOf("values-hi")),
        AppLocaleOption("hr", UiText.DynamicString("Hrvatski"), "Croatian", listOf("values-hr")),
        AppLocaleOption("ht", UiText.DynamicString("Kreyòl ayisyen"), "Haitian Creole", listOf("values-ht")),
        AppLocaleOption("hu", UiText.DynamicString("Magyar"), "Hungarian", listOf("values-hu")),
        AppLocaleOption("id", UiText.DynamicString("Bahasa Indonesia"), "Indonesian", listOf("in", "values-in")),
        AppLocaleOption("is", UiText.DynamicString("Íslenska"), "Icelandic", listOf("values-is")),
        AppLocaleOption("it", UiText.DynamicString("Italiano"), "Italian", listOf("values-it")),
        AppLocaleOption("ja", UiText.DynamicString("日本語"), "Japanese", listOf("values-ja")),
        AppLocaleOption("ka", UiText.DynamicString("ქართული"), "Georgian", listOf("values-ka")),
        AppLocaleOption("kn", UiText.DynamicString("ಕನ್ನಡ"), "Kannada", listOf("values-kn")),
        AppLocaleOption("ko", UiText.DynamicString("한국어"), "Korean", listOf("values-ko")),
        AppLocaleOption("lt", UiText.DynamicString("Lietuvių"), "Lithuanian", listOf("values-lt")),
        AppLocaleOption("lv", UiText.DynamicString("Latviešu"), "Latvian", listOf("values-lv")),
        AppLocaleOption("mk", UiText.DynamicString("Македонски"), "Macedonian", listOf("values-mk")),
        AppLocaleOption("mr", UiText.DynamicString("मराठी"), "Marathi", listOf("values-mr")),
        AppLocaleOption("ms", UiText.DynamicString("Bahasa Melayu"), "Malay", listOf("values-ms")),
        AppLocaleOption("mt", UiText.DynamicString("Malti"), "Maltese", listOf("values-mt")),
        AppLocaleOption("nb", UiText.DynamicString("Norsk bokmål"), "Norwegian Bokmål", listOf("no", "norwegian", "values-nb")),
        AppLocaleOption("nl", UiText.DynamicString("Nederlands"), "Dutch", listOf("values-nl")),
        AppLocaleOption("pl", UiText.DynamicString("Polski"), "Polish", listOf("values-pl")),
        AppLocaleOption("pt", UiText.DynamicString("Português"), "Portuguese", listOf("values-pt")),
        AppLocaleOption("ro", UiText.DynamicString("Română"), "Romanian", listOf("values-ro")),
        AppLocaleOption("ru", UiText.DynamicString("Русский"), "Russian", listOf("values-ru")),
        AppLocaleOption("sk", UiText.DynamicString("Slovenčina"), "Slovak", listOf("values-sk")),
        AppLocaleOption("sl", UiText.DynamicString("Slovenščina"), "Slovenian", listOf("values-sl")),
        AppLocaleOption("sq", UiText.DynamicString("Shqip"), "Albanian", listOf("values-sq")),
        AppLocaleOption("sv", UiText.DynamicString("Svenska"), "Swedish", listOf("values-sv")),
        AppLocaleOption("sw", UiText.DynamicString("Kiswahili"), "Swahili", listOf("values-sw")),
        AppLocaleOption("ta", UiText.DynamicString("தமிழ்"), "Tamil", listOf("values-ta")),
        AppLocaleOption("te", UiText.DynamicString("తెలుగు"), "Telugu", listOf("values-te")),
        AppLocaleOption("th", UiText.DynamicString("ไทย"), "Thai", listOf("values-th")),
        AppLocaleOption("tr", UiText.DynamicString("Türkçe"), "Turkish", listOf("values-tr")),
        AppLocaleOption("uk", UiText.DynamicString("Українська"), "Ukrainian", listOf("values-uk")),
        AppLocaleOption("ur", UiText.DynamicString("اردو"), "Urdu", listOf("values-ur"), isRtl = true),
        AppLocaleOption("vi", UiText.DynamicString("Tiếng Việt"), "Vietnamese", listOf("values-vi")),
        AppLocaleOption("zh-CN", UiText.DynamicString("简体中文"), "Simplified Chinese", listOf("zh", "zh-hans", "zh-rcn", "values-zh-rcn", "chinese")),
        AppLocaleOption("zh-TW", UiText.DynamicString("繁體中文"), "Traditional Chinese", listOf("zh-hant", "zh-hk", "zh-rtw", "values-zh-rtw", "chinese"))
    )

    fun isPerAppLanguageSupported(): Boolean = true

    fun isSystemPerAppSettingsSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun availableOptions(context: Context): List<AppLocaleOption> =
        availableOptions(includeDebugPseudolocales = isDebuggable(context))

    fun availableOptions(includeDebugPseudolocales: Boolean): List<AppLocaleOption> = buildList {
        add(
            AppLocaleOption(
                tag = "",
                label = UiText.StringResource(R.string.settings_language_system_default),
                englishName = "System Default",
                aliases = listOf("auto", "default", "device")
            )
        )
        addAll(CORE_LANGUAGE_OPTIONS)
        if (includeDebugPseudolocales) {
            add(
                AppLocaleOption(
                    tag = "en-XA",
                    label = UiText.StringResource(R.string.settings_language_pseudo_en_xa),
                    englishName = "Pseudolocale (Accented English)",
                    aliases = listOf("pseudo", "en-xa")
                )
            )
            add(
                AppLocaleOption(
                    tag = "ar-XB",
                    label = UiText.StringResource(R.string.settings_language_pseudo_ar_xb),
                    englishName = "Pseudolocale (RTL BiDi)",
                    aliases = listOf("pseudo", "ar-xb", "rtl"),
                    isRtl = true
                )
            )
        }
    }

    fun currentAppLocaleTag(context: Context): String {
        val compatLocales = AppCompatDelegate.getApplicationLocales()
        if (!compatLocales.isEmpty) {
            return compatLocales[0]?.toLanguageTag().orEmpty()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            val locales = localeManager?.applicationLocales
            if (locales != null && !locales.isEmpty) {
                return locales[0]?.toLanguageTag().orEmpty()
            }
        }
        return ""
    }

    fun resolveSelectedOptionTag(currentTag: String, options: List<AppLocaleOption>): String {
        val normalized = normalizeTag(currentTag)
        if (normalized.isBlank()) return ""
        options.firstOrNull { it.tag.equals(normalized, ignoreCase = true) }?.let { return it.tag }
        options.firstOrNull { opt ->
            opt.aliases.any { it.equals(normalized, ignoreCase = true) }
        }?.let { return it.tag }
        val langPrefix = normalized.substringBefore('-')
        options.firstOrNull {
            it.tag.isNotBlank() && it.tag.substringBefore('-').equals(langPrefix, ignoreCase = true)
        }?.let { return it.tag }
        return ""
    }

    private fun normalizeTag(rawTag: String): String {
        val cleaned = rawTag.trim().replace('_', '-')
        if (cleaned.isBlank()) return ""
        val lower = cleaned.lowercase(Locale.ROOT)
        return when {
            lower == "iw" || lower.startsWith("iw-") -> "he"
            lower == "in" || lower.startsWith("in-") -> "id"
            lower == "no" || lower.startsWith("no-") -> "nb"
            lower == "tl" || lower.startsWith("tl-") -> "fil"
            lower.startsWith("zh-hant") || lower == "zh-tw" || lower == "zh-hk" || lower == "zh-mo" -> "zh-TW"
            lower.startsWith("zh-hans") || lower == "zh-cn" || lower == "zh-sg" || lower == "zh" -> "zh-CN"
            lower.startsWith("en-xa") -> "en-XA"
            lower.startsWith("ar-xb") -> "ar-XB"
            else -> cleaned
        }
    }

    fun localizedSubtitle(
        option: AppLocaleOption,
        displayLocale: Locale = Locale.getDefault()
    ): String {
        if (option.tag.isBlank()) return option.englishName
        if (option.tag.equals("en-XA", ignoreCase = true) || option.tag.equals("ar-XB", ignoreCase = true)) {
            return option.englishName
        }
        val resolved = runCatching {
            Locale.forLanguageTag(option.tag).getDisplayName(displayLocale)
        }.getOrNull().orEmpty()
        return resolved.takeIf { it.isNotBlank() && !it.equals(option.tag, ignoreCase = true) }
            ?: option.englishName
    }

    fun filterOptions(
        options: List<AppLocaleOption>,
        rawQuery: String,
        displayLocale: Locale = Locale.getDefault()
    ): List<AppLocaleOption> {
        val query = rawQuery.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return options
        val tokens = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        return options.filter { option ->
            val endonym = when (val label = option.label) {
                is UiText.DynamicString -> label.value
                else -> ""
            }
            val localized = localizedSubtitle(option, displayLocale)
            val haystack = buildString {
                append(endonym).append(' ')
                append(localized).append(' ')
                append(option.englishName).append(' ')
                append(option.tag).append(' ')
                if (option.isRtl) append("rtl ")
                option.aliases.forEach { append(it).append(' ') }
            }.lowercase(Locale.ROOT)
            tokens.all { token -> haystack.contains(token) }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun setAppLocaleTag(context: Context, tag: String) {
        val canonical = normalizeTag(tag)
        val localeList = if (canonical.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(canonical)
        }
        AppCompatDelegate.setApplicationLocales(localeList)
    }

    fun openSystemAppLanguageSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(
                Settings.ACTION_APP_LOCALE_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            )
        } else {
            Intent(Settings.ACTION_LOCALE_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_LOCALE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
