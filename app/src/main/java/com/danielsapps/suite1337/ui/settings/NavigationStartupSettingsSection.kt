package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.FeatureCategory
import com.danielsapps.suite1337.ui.navigation.NavigationOrderEditor

/** Navigation drawer ordering, default start destination and feature visibility cards. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NavigationStartupSettingsSection(
    settings: AppSettings,
    onSetShowAllFeatures: (Boolean) -> Unit,
    onSetFeatureEnabled: (AppFeature, Boolean) -> Unit,
    onResetHiddenFeatures: () -> Unit,
    onSetDefaultStartDestination: (String) -> Unit,
    onSetDrawerSectionOrder: (List<String>) -> Unit,
    onSetDrawerSubItemOrder: (String, List<String>) -> Unit,
    onResetNavigationOrder: () -> Unit,
    onSetFeatureIdEnabled: (String, Boolean) -> Unit,
    onSetFeatureIdsEnabled: (Collection<String>, Boolean) -> Unit,
    q: String
) {
    val resources = LocalResources.current

    // ---- 1b. Navigation & Startup ----
    if (settingsQueryMatches(q, "navigation", "startup", "drawer", "menu", "order", "default", "gallery", "media studio", "music", "ai", "activity", "settings")) {
        SettingsSectionCard(title = stringResource(R.string.settings_navigation_section_title)) {
            NavigationOrderEditor(
                settings = settings,
                onSetSectionOrder = onSetDrawerSectionOrder,
                onSetSubItemOrder = onSetDrawerSubItemOrder,
                onSetDefaultStartDestination = onSetDefaultStartDestination,
                onSetFeatureIdEnabled = onSetFeatureIdEnabled,
                onSetFeatureIdsEnabled = onSetFeatureIdsEnabled,
                onResetMenuOrder = onResetNavigationOrder,
                compactMode = false
            )
        }
    }

    // ---- 2. Feature Visibility (Hide Unwanted Features) ----
    val matchingFeatures = AppFeature.implementedEntries.filter {
        settingsQueryMatches(q, 
            resources.getString(it.titleRes),
            resources.getString(it.descriptionRes),
            resources.getString(it.category.titleRes),
            "hide",
            "feature",
            "visibility"
        )
    }

    if (matchingFeatures.isNotEmpty() || settingsQueryMatches(q, "features", "customize", "show all")) {
        SettingsSectionCard(title = stringResource(R.string.settings_features_section_title)) {
            Text(
                text = stringResource(R.string.settings_features_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_features_show_all_title),
                subtitle = stringResource(R.string.settings_features_show_all_sub),
                checked = settings.showAllFeatures,
                onCheckedChange = onSetShowAllFeatures
            )
            if (!settings.showAllFeatures || settings.hiddenFeatureIds.isNotEmpty()) {
                TextButton(
                    onClick = onResetHiddenFeatures,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null)
                    Text("  " + stringResource(R.string.settings_features_reset_all))
                }
            }

            FeatureCategory.entries.forEach { category ->
                val catFeatures = matchingFeatures.filter { it.category == category }
                if (catFeatures.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = stringResource(category.titleRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    catFeatures.forEach { feature ->
                        SettingsSwitchRow(
                            title = stringResource(feature.titleRes),
                            subtitle = stringResource(feature.descriptionRes),
                            checked = settings.isFeatureVisible(feature),
                            onCheckedChange = { enabled ->
                                onSetFeatureEnabled(feature, enabled)
                            }
                        )
                    }
                }
            }
        }
    }
}
