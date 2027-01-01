package com.danielsapps.suite1337.core.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroCodec

internal object NotepadSettingsKeys {
    val keySavedMacrosJson = stringPreferencesKey("notepad_saved_macros_json")
    val keyAutoTrimTrailingWs = booleanPreferencesKey("notepad_auto_trim_trailing_ws_on_save")
    val keyTabWidth = intPreferencesKey("notepad_tab_width")
}

internal object AppSettingsNotepadCodec {
    const val DEFAULT_TAB_WIDTH = 4
    val ALLOWED_TAB_WIDTHS = setOf(2, 4, 8)

    fun normalizeTabWidth(raw: Int?): Int =
        if (raw != null && raw in ALLOWED_TAB_WIDTHS) raw else DEFAULT_TAB_WIDTH

    fun applyFromPrefs(prefs: Preferences, settings: AppSettings): AppSettings =
        settings.copy(
            notepadSavedMacrosJson = prefs[NotepadSettingsKeys.keySavedMacrosJson]
                ?.takeIf { it.isNotBlank() } ?: "[]",
            notepadAutoTrimTrailingWhitespaceOnSave =
                prefs[NotepadSettingsKeys.keyAutoTrimTrailingWs] ?: false,
            notepadTabWidth = normalizeTabWidth(prefs[NotepadSettingsKeys.keyTabWidth])
        )

    fun writeToPrefs(
        prefs: MutablePreferences,
        restored: AppSettings,
        existingMacrosJson: String,
        mergeCollections: Boolean
    ) {
        prefs[NotepadSettingsKeys.keySavedMacrosJson] = if (mergeCollections) {
            NotepadMacroCodec.mergeJson(existingMacrosJson, restored.notepadSavedMacrosJson)
        } else {
            restored.notepadSavedMacrosJson.ifBlank { "[]" }
        }
        prefs[NotepadSettingsKeys.keyAutoTrimTrailingWs] =
            restored.notepadAutoTrimTrailingWhitespaceOnSave
        prefs[NotepadSettingsKeys.keyTabWidth] = normalizeTabWidth(restored.notepadTabWidth)
    }
}

internal suspend fun AppSettingsPreferences.setNotepadSavedMacrosJsonImpl(json: String) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[NotepadSettingsKeys.keySavedMacrosJson] = json.ifBlank { "[]" }
    }
}

internal suspend fun AppSettingsPreferences.setNotepadAutoTrimTrailingWhitespaceOnSaveImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[NotepadSettingsKeys.keyAutoTrimTrailingWs] = enabled
    }
}

internal suspend fun AppSettingsPreferences.setNotepadTabWidthImpl(width: Int) {
    val clean = AppSettingsNotepadCodec.normalizeTabWidth(width)
    context.appSettingsDataStore.edit { prefs ->
        prefs[NotepadSettingsKeys.keyTabWidth] = clean
    }
}
