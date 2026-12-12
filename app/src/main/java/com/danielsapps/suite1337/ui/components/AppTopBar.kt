package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText

/**
 * Navigation chrome context provided by [com.danielsapps.suite1337.ui.navigation.AppNavigationDrawer]
 * so shared [AppTopBar] instances automatically show the 3-line hamburger menu button on
 * top-level / drawer-launched screens and a back arrow on drilled-in child screens.
 */
data class AppNavigationChrome(
    val openDrawer: () -> Unit,
    val isTopLevelDrawerEntry: Boolean,
    val canNavigateBack: Boolean
)

val LocalAppNavigationChrome = compositionLocalOf<AppNavigationChrome?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: UiText,
    subtitle: UiText? = null,
    onBack: (() -> Unit)? = null,
    navigationIconOverride: (@Composable () -> Unit)? = null,
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
    actions: @Composable RowScope.() -> Unit = {}
) {
    AppTopBar(
        title = title.asString(),
        subtitle = subtitle?.asString(),
        onBack = onBack,
        navigationIconOverride = navigationIconOverride,
        colors = colors,
        actions = actions
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    navigationIconOverride: (@Composable () -> Unit)? = null,
    colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
    actions: @Composable RowScope.() -> Unit = {}
) {
    val chrome = LocalAppNavigationChrome.current
    val showHamburger = chrome != null && (chrome.isTopLevelDrawerEntry || !chrome.canNavigateBack || onBack == null)

    TopAppBar(
        colors = colors,
        title = {
            if (subtitle.isNullOrBlank()) {
                Text(
                    text = title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                val subtitleColor = if (colors.titleContentColor != Color.Unspecified) {
                    colors.titleContentColor.copy(alpha = 0.78f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column {
                    Text(
                        text = title,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        navigationIcon = {
            when {
                navigationIconOverride != null -> navigationIconOverride()
                showHamburger -> {
                    IconButton(onClick = chrome.openDrawer) {
                        Icon(
                            imageVector = Icons.Rounded.Menu,
                            contentDescription = stringResource(R.string.nav_open_drawer)
                        )
                    }
                }
                onBack != null -> {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            }
        },
        actions = actions
    )
}
