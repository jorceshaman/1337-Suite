package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.ui.settings.LanguageSettingsSection
import com.danielsapps.suite1337.ui.settings.NavigationStartupSettingsSection
import com.danielsapps.suite1337.ui.settings.SettingsSectionCard
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.settingsQueryMatches

@Composable
internal fun NavigationLanguageSettingsSection(
    settings: AppSettings,
    showSetupWizardCard: Boolean,
    onRerunSetupWizard: (() -> Unit)?,
    onSetAppThemeMode: (AppThemeMode) -> Unit,
    onSetDefaultStartDestination: (String) -> Unit,
    onSetShowAllFeatures: (Boolean) -> Unit,
    onSetFeatureEnabled: (AppFeature, Boolean) -> Unit,
    onResetHiddenFeatures: () -> Unit,
    onSetDrawerSectionOrder: (List<String>) -> Unit,
    onSetDrawerSubItemOrder: (String, List<String>) -> Unit,
    onResetNavigationOrder: () -> Unit,
    onSetFeatureIdEnabled: (String, Boolean) -> Unit,
    onSetFeatureIdsEnabled: (Collection<String>, Boolean) -> Unit,
    q: String
) {
    LanguageSettingsSection(q = q)

    if (settingsQueryMatches(q, "theme", "dark", "amoled", "light", "system", "appearance", "startup", "default", "home")) {
        val startItems = remember(settings.hiddenFeatureIds, settings.showAllFeatures) {
            DrawerDestinationRegistry.items.filter { item ->
                DrawerDestinationRegistry.isItemVisible(item, settings)
            }.ifEmpty { DrawerDestinationRegistry.items }
        }
        val selectedStart = startItems.firstOrNull {
            it.id == settings.defaultStartDestination || it.route == settings.defaultStartDestination
        } ?: startItems.firstOrNull { it.id == DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS } ?: startItems.first()
        val themeLabels = mapOf(
            AppThemeMode.DARK to stringResource(R.string.settings_theme_mode_dark),
            AppThemeMode.AMOLED_BLACK to stringResource(R.string.settings_theme_mode_amoled),
            AppThemeMode.SYSTEM to stringResource(R.string.settings_theme_mode_system),
            AppThemeMode.LIGHT to stringResource(R.string.settings_theme_mode_light)
        )
        val startLabels = startItems.associate { it.id to stringResource(it.titleRes) }

        SettingsSectionCard(title = stringResource(R.string.settings_theme_mode_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_theme_mode_title),
                subtitle = stringResource(R.string.settings_theme_mode_sub),
                options = AppThemeMode.entries,
                selectedOption = settings.appThemeMode,
                optionLabel = { themeLabels[it] ?: it.name },
                onOptionSelected = onSetAppThemeMode
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_item_startup_screen_title),
                subtitle = stringResource(R.string.settings_item_startup_screen_sub),
                options = startItems,
                selectedOption = selectedStart,
                optionLabel = { startLabels[it.id] ?: it.id },
                onOptionSelected = { onSetDefaultStartDestination(it.id) }
            )
        }
    }

    NavigationStartupSettingsSection(
        settings = settings,
        onSetShowAllFeatures = onSetShowAllFeatures,
        onSetFeatureEnabled = onSetFeatureEnabled,
        onResetHiddenFeatures = onResetHiddenFeatures,
        onSetDefaultStartDestination = onSetDefaultStartDestination,
        onSetDrawerSectionOrder = onSetDrawerSectionOrder,
        onSetDrawerSubItemOrder = onSetDrawerSubItemOrder,
        onResetNavigationOrder = onResetNavigationOrder,
        onSetFeatureIdEnabled = onSetFeatureIdEnabled,
        onSetFeatureIdsEnabled = onSetFeatureIdsEnabled,
        q = q
    )

    if (showSetupWizardCard && onRerunSetupWizard != null) {
        SettingsSectionCard(title = stringResource(R.string.settings_item_setup_wizard_title)) {
            Text(
                text = stringResource(R.string.settings_item_setup_wizard_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onRerunSetupWizard,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.settings_item_setup_wizard_title))
            }
        }
    }
}
