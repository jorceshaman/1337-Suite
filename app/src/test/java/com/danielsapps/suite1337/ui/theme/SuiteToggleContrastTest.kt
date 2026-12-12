package com.danielsapps.suite1337.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.danielsapps.suite1337.ui.components.SuiteContrastMath
import com.danielsapps.suite1337.ui.components.resolveSuiteSwitchPalette
import org.junit.Assert.assertTrue
import org.junit.Test

class SuiteToggleContrastTest {

    private fun assertOffStateSwitchContrast(label: String, scheme: ColorScheme) {
        val palette = resolveSuiteSwitchPalette(scheme)
        val surfaces = listOf(
            "background" to scheme.background,
            "surface" to scheme.surface,
            "surfaceVariant" to scheme.surfaceVariant,
            "surfaceContainer" to scheme.surfaceContainer,
            "surfaceContainerHigh" to scheme.surfaceContainerHigh
        )

        surfaces.forEach { (surfaceName, bg) ->
            val borderRatio = SuiteContrastMath.contrastRatio(palette.uncheckedBorderColor, bg)
            assertTrue(
                "$label: uncheckedBorderColor vs $surfaceName ratio $borderRatio must be >= 3.0",
                borderRatio >= 3.0
            )
        }

        val thumbVsTrack = SuiteContrastMath.contrastRatio(
            palette.uncheckedThumbColor,
            palette.uncheckedTrackColor
        )
        assertTrue(
            "$label: uncheckedThumbColor vs uncheckedTrackColor ratio $thumbVsTrack must be >= 3.0",
            thumbVsTrack >= 3.0
        )

        val borderVsTrack = SuiteContrastMath.contrastRatio(
            palette.uncheckedBorderColor,
            palette.uncheckedTrackColor
        )
        assertTrue(
            "$label: uncheckedBorderColor vs uncheckedTrackColor ratio $borderVsTrack must be >= 3.0",
            borderVsTrack >= 3.0
        )

        val trackDistinctFromBg = SuiteContrastMath.contrastRatio(
            palette.uncheckedTrackColor,
            scheme.background
        )
        assertTrue(
            "$label: uncheckedTrackColor vs background must be visually distinct (> 1.15, got $trackDistinctFromBg)",
            trackDistinctFromBg > 1.15
        )
    }

    @Test
    fun `built-in Light Dark and AMOLED themes meet off-state switch contrast ratios`() {
        assertOffStateSwitchContrast("Light", buildSuiteLightColorScheme())
        assertOffStateSwitchContrast("Studio Dark", buildSuiteDarkColorScheme())
        assertOffStateSwitchContrast("AMOLED Black", buildSuiteAmoledColorScheme())
    }

    @Test
    fun `washed-out dynamic Material You dark and light schemes are enforced to high contrast`() {
        val washedOutDynamicDark = darkColorScheme(
            background = Color(0xFF121212),
            surface = Color(0xFF121212),
            surfaceVariant = Color(0xFF181818),
            surfaceContainer = Color(0xFF1A1A1A),
            surfaceContainerHigh = Color(0xFF1D1D1D),
            surfaceContainerHighest = Color(0xFF1E1E1E),
            outline = Color(0xFF2B2B2B),
            outlineVariant = Color(0xFF222222),
            onSurfaceVariant = Color(0xFF333333)
        )
        val enforcedDark = enforceHighContrastScheme(washedOutDynamicDark, darkTheme = true, amoledBlack = false)
        assertOffStateSwitchContrast("Dynamic Dark Enforced", enforcedDark)

        val enforcedAmoled = enforceHighContrastScheme(washedOutDynamicDark, darkTheme = true, amoledBlack = true)
        assertOffStateSwitchContrast("Dynamic AMOLED Enforced", enforcedAmoled)

        val washedOutDynamicLight = lightColorScheme(
            background = Color(0xFFFDFDFD),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFF0F0F0),
            surfaceContainer = Color(0xFFF3F3F3),
            surfaceContainerHigh = Color(0xFFEDEDED),
            surfaceContainerHighest = Color(0xFFEBEBEB),
            outline = Color(0xFFDCDCDC),
            outlineVariant = Color(0xFFE5E5E5),
            onSurfaceVariant = Color(0xFFCFCFCF)
        )
        val enforcedLight = enforceHighContrastScheme(washedOutDynamicLight, darkTheme = false, amoledBlack = false)
        assertOffStateSwitchContrast("Dynamic Light Enforced", enforcedLight)
    }
}
