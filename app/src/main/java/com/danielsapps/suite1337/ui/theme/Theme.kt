package com.danielsapps.suite1337.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.danielsapps.suite1337.ui.components.SuiteContrastMath

fun buildSuiteDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = EmeraldPrimaryDark,
    onPrimary = OnEmeraldPrimaryDark,
    primaryContainer = EmeraldContainerDark,
    onPrimaryContainer = OnEmeraldContainerDark,
    secondary = CyanSecondaryDark,
    onSecondary = OnCyanSecondaryDark,
    secondaryContainer = CyanContainerDark,
    onSecondaryContainer = OnCyanContainerDark,
    tertiary = AmberTertiaryDark,
    onTertiary = OnAmberTertiaryDark,
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = OnAmberContainerDark,
    background = StudioBackgroundDark,
    onBackground = StudioOnSurfaceDark,
    surface = StudioSurfaceDark,
    onSurface = StudioOnSurfaceDark,
    surfaceVariant = StudioSurfaceVariantDark,
    onSurfaceVariant = StudioOnSurfaceVariantDark,
    surfaceContainerLowest = StudioSurfaceContainerLowestDark,
    surfaceContainerLow = StudioSurfaceContainerLowDark,
    surfaceContainer = StudioSurfaceContainerDark,
    surfaceContainerHigh = StudioSurfaceContainerHighDark,
    surfaceContainerHighest = StudioSurfaceContainerHighestDark,
    outline = StudioOutlineDark,
    outlineVariant = StudioOutlineVariantDark
)

fun buildSuiteAmoledColorScheme(): ColorScheme = darkColorScheme(
    primary = EmeraldPrimaryDark,
    onPrimary = OnEmeraldPrimaryDark,
    primaryContainer = EmeraldContainerDark,
    onPrimaryContainer = OnEmeraldContainerDark,
    secondary = CyanSecondaryDark,
    onSecondary = OnCyanSecondaryDark,
    secondaryContainer = CyanContainerDark,
    onSecondaryContainer = OnCyanContainerDark,
    tertiary = AmberTertiaryDark,
    onTertiary = OnAmberTertiaryDark,
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = OnAmberContainerDark,
    background = AmoledBackgroundDark,
    onBackground = AmoledOnSurfaceDark,
    surface = AmoledSurfaceDark,
    onSurface = AmoledOnSurfaceDark,
    surfaceVariant = AmoledSurfaceVariantDark,
    onSurfaceVariant = AmoledOnSurfaceVariantDark,
    surfaceContainerLowest = AmoledSurfaceContainerLowestDark,
    surfaceContainerLow = AmoledSurfaceContainerLowDark,
    surfaceContainer = AmoledSurfaceContainerDark,
    surfaceContainerHigh = AmoledSurfaceContainerHighDark,
    surfaceContainerHighest = AmoledSurfaceContainerHighestDark,
    outline = AmoledOutlineDark,
    outlineVariant = AmoledOutlineVariantDark
)

fun buildSuiteLightColorScheme(): ColorScheme = lightColorScheme(
    primary = EmeraldPrimaryLight,
    onPrimary = OnEmeraldPrimaryLight,
    primaryContainer = EmeraldContainerLight,
    onPrimaryContainer = OnEmeraldContainerLight,
    secondary = CyanSecondaryLight,
    onSecondary = OnCyanSecondaryLight,
    secondaryContainer = CyanContainerLight,
    onSecondaryContainer = OnCyanContainerLight,
    tertiary = AmberTertiaryLight,
    onTertiary = OnAmberTertiaryLight,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = OnAmberContainerLight,
    background = StudioBackgroundLight,
    onBackground = StudioOnSurfaceLight,
    surface = StudioSurfaceLight,
    onSurface = StudioOnSurfaceLight,
    surfaceVariant = StudioSurfaceVariantLight,
    onSurfaceVariant = StudioOnSurfaceVariantLight,
    surfaceContainerLowest = StudioSurfaceContainerLowestLight,
    surfaceContainerLow = StudioSurfaceContainerLowLight,
    surfaceContainer = StudioSurfaceContainerLight,
    surfaceContainerHigh = StudioSurfaceContainerHighLight,
    surfaceContainerHighest = StudioSurfaceContainerHighestLight,
    outline = StudioOutlineLight,
    outlineVariant = StudioOutlineVariantLight
)

private val DarkColorScheme = buildSuiteDarkColorScheme()
private val AmoledDarkColorScheme = buildSuiteAmoledColorScheme()
private val LightColorScheme = buildSuiteLightColorScheme()

/**
 * Ensures `outline`, `outlineVariant`, `onSurfaceVariant`, and `surfaceContainerHighest` always
 * meet high-contrast WCAG floors against `background`, `surface`, `surfaceVariant`, and modal
 * container surfaces—even when derived from dynamic Material You wallpapers or AMOLED pitch black.
 */
fun enforceHighContrastScheme(
    scheme: ColorScheme,
    darkTheme: Boolean,
    amoledBlack: Boolean = false
): ColorScheme {
    val base = if (amoledBlack && darkTheme) {
        scheme.copy(
            background = AmoledBackgroundDark,
            surface = AmoledSurfaceDark,
            surfaceContainerLowest = AmoledSurfaceContainerLowestDark,
            surfaceContainerLow = if (SuiteContrastMath.relativeLuminance(scheme.surfaceContainerLow) > 0.04) {
                AmoledSurfaceContainerLowDark
            } else {
                scheme.surfaceContainerLow
            },
            surfaceContainer = if (SuiteContrastMath.relativeLuminance(scheme.surfaceContainer) > 0.06) {
                AmoledSurfaceContainerDark
            } else {
                scheme.surfaceContainer
            }
        )
    } else {
        scheme
    }

    val safeSurfaceHighest = if (darkTheme) {
        val currentLum = SuiteContrastMath.relativeLuminance(base.surfaceContainerHighest)
        val surfaceLum = SuiteContrastMath.relativeLuminance(base.surface)
        if (currentLum < surfaceLum + 0.025 || currentLum > 0.14) {
            if (amoledBlack) AmoledSurfaceContainerHighestDark else StudioSurfaceContainerHighestDark
        } else {
            base.surfaceContainerHighest
        }
    } else {
        val currentLum = SuiteContrastMath.relativeLuminance(base.surfaceContainerHighest)
        val surfaceLum = SuiteContrastMath.relativeLuminance(base.surface)
        if (currentLum > surfaceLum - 0.08 || currentLum < 0.55) {
            StudioSurfaceContainerHighestLight
        } else {
            base.surfaceContainerHighest
        }
    }

    val referenceSurfaces = listOf(
        base.background,
        base.surface,
        base.surfaceVariant,
        base.surfaceContainer,
        base.surfaceContainerHigh,
        safeSurfaceHighest
    )

    val safeOutline = SuiteContrastMath.ensureMinContrastAcross(
        fg = base.outline.copy(alpha = 1f),
        backgrounds = referenceSurfaces,
        minRatio = 4.2,
        preferLighter = darkTheme
    )
    val safeOutlineVariant = SuiteContrastMath.ensureMinContrastAcross(
        fg = base.outlineVariant.copy(alpha = 1f),
        backgrounds = listOf(base.background, base.surface, base.surfaceVariant, base.surfaceContainerHigh),
        minRatio = 3.0,
        preferLighter = darkTheme
    )
    val safeOnSurfaceVariant = SuiteContrastMath.ensureMinContrastAcross(
        fg = base.onSurfaceVariant.copy(alpha = 1f),
        backgrounds = referenceSurfaces,
        minRatio = 4.8,
        preferLighter = darkTheme
    )

    return base.copy(
        surfaceContainerHighest = safeSurfaceHighest,
        outline = safeOutline,
        outlineVariant = safeOutlineVariant,
        onSurfaceVariant = safeOnSurfaceVariant
    )
}

@Composable
fun _1337VideoEditorTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            val rawDynamic = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            enforceHighContrastScheme(rawDynamic, darkTheme = darkTheme, amoledBlack = amoledBlack)
        }
        darkTheme && amoledBlack -> AmoledDarkColorScheme
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity() ?: return@SideEffect
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
