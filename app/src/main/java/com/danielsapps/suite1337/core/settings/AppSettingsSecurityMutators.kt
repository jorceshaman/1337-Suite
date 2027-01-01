package com.danielsapps.suite1337.core.settings

import androidx.annotation.StringRes
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.danielsapps.suite1337.R

enum class ExportCollisionRule(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    AUTO_INCREMENT(
        labelRes = R.string.collision_auto_increment_label,
        subtitleRes = R.string.collision_auto_increment_sub
    ),
    APPEND_TIMESTAMP(
        labelRes = R.string.collision_append_timestamp_label,
        subtitleRes = R.string.collision_append_timestamp_sub
    )
}

enum class DuplicateSelectionStrategy(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    KEEP_HIGHEST_QUALITY(
        labelRes = R.string.dup_strategy_highest_quality_label,
        subtitleRes = R.string.dup_strategy_highest_quality_sub
    ),
    KEEP_LOWEST_RESOLUTION(
        labelRes = R.string.dup_strategy_lowest_res_label,
        subtitleRes = R.string.dup_strategy_lowest_res_sub
    ),
    KEEP_OLDEST(
        labelRes = R.string.dup_strategy_oldest_label,
        subtitleRes = R.string.dup_strategy_oldest_sub
    ),
    KEEP_NEWEST(
        labelRes = R.string.dup_strategy_newest_label,
        subtitleRes = R.string.dup_strategy_newest_sub
    ),
    KEEP_LARGEST_FILE(
        labelRes = R.string.dup_strategy_largest_label,
        subtitleRes = R.string.dup_strategy_largest_sub
    ),
    KEEP_CLEAN_FILENAME(
        labelRes = R.string.dup_strategy_clean_name_label,
        subtitleRes = R.string.dup_strategy_clean_name_sub
    ),
    KEEP_RAW_LOSSLESS_MASTER(
        labelRes = R.string.dup_strategy_raw_master_label,
        subtitleRes = R.string.dup_strategy_raw_master_sub
    ),
    MANUAL_NONE(
        labelRes = R.string.dup_strategy_manual_label,
        subtitleRes = R.string.dup_strategy_manual_sub
    )
}

internal object SecuritySettingsKeys {
    val keyKeepassClipboardClearSeconds = intPreferencesKey("keepass_clipboard_clear_seconds")
    val keyKeepassAutofillEnabled = booleanPreferencesKey("keepass_autofill_enabled")
    val keyKeepassVaultBookmarksJson = stringPreferencesKey("keepass_vault_bookmarks_json")
}

internal object AppSettingsSecurityCodec {
    const val DEFAULT_CLIPBOARD_CLEAR_SECONDS = 30
    val ALLOWED_CLIPBOARD_TIMEOUTS = setOf(15, 30, 60)

    fun normalizeClipboardClearSeconds(raw: Int?): Int =
        if (raw != null && raw in ALLOWED_CLIPBOARD_TIMEOUTS) raw else DEFAULT_CLIPBOARD_CLEAR_SECONDS

    fun applyFromPrefs(prefs: Preferences, settings: AppSettings): AppSettings =
        settings.copy(
            keepassClipboardClearSeconds = normalizeClipboardClearSeconds(
                prefs[SecuritySettingsKeys.keyKeepassClipboardClearSeconds]
            ),
            keepassAutofillEnabled = prefs[SecuritySettingsKeys.keyKeepassAutofillEnabled] ?: false,
            keepassVaultBookmarksJson = prefs[SecuritySettingsKeys.keyKeepassVaultBookmarksJson]
                ?.takeIf { it.isNotBlank() } ?: "[]"
        )

    fun writeToPrefs(
        prefs: MutablePreferences,
        restored: AppSettings
    ) {
        prefs[SecuritySettingsKeys.keyKeepassClipboardClearSeconds] =
            normalizeClipboardClearSeconds(restored.keepassClipboardClearSeconds)
        prefs[SecuritySettingsKeys.keyKeepassAutofillEnabled] = restored.keepassAutofillEnabled
        prefs[SecuritySettingsKeys.keyKeepassVaultBookmarksJson] =
            restored.keepassVaultBookmarksJson.ifBlank { "[]" }
    }
}

internal suspend fun AppSettingsPreferences.setKeepassClipboardClearSecondsImpl(seconds: Int) {
    val clean = AppSettingsSecurityCodec.normalizeClipboardClearSeconds(seconds)
    context.appSettingsDataStore.edit { prefs ->
        prefs[SecuritySettingsKeys.keyKeepassClipboardClearSeconds] = clean
    }
}

internal suspend fun AppSettingsPreferences.setKeepassAutofillEnabledImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[SecuritySettingsKeys.keyKeepassAutofillEnabled] = enabled
    }
}

internal suspend fun AppSettingsPreferences.setKeepassVaultBookmarksJsonImpl(json: String) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[SecuritySettingsKeys.keyKeepassVaultBookmarksJson] = json.ifBlank { "[]" }
    }
}
