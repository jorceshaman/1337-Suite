package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin WCAG 2.1 luminance & contrast helpers used by both Compose theme enforcement
 * and JVM unit tests.
 */
object SuiteContrastMath {

    fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble().coerceIn(0.0, 1.0)
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        val r = linearize(color.red)
        val g = linearize(color.green)
        val b = linearize(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun compositeOver(fg: Color, bg: Color): Color {
        val srcA = fg.alpha.coerceIn(0f, 1f)
        val dstA = bg.alpha.coerceIn(0f, 1f)
        val outA = srcA + dstA * (1f - srcA)
        if (outA <= 1e-6f) return Color.Transparent
        val r = (fg.red * srcA + bg.red * dstA * (1f - srcA)) / outA
        val g = (fg.green * srcA + bg.green * dstA * (1f - srcA)) / outA
        val b = (fg.blue * srcA + bg.blue * dstA * (1f - srcA)) / outA
        return Color(red = r, green = g, blue = b, alpha = outA)
    }

    fun contrastRatio(fg: Color, bg: Color): Double {
        val effectiveFg = if (fg.alpha < 1f) compositeOver(fg, bg) else fg
        val l1 = relativeLuminance(effectiveFg)
        val l2 = relativeLuminance(bg)
        val bright = max(l1, l2)
        val dark = min(l1, l2)
        return (bright + 0.05) / (dark + 0.05)
    }

    fun ensureMinContrast(
        fg: Color,
        bg: Color,
        minRatio: Double,
        preferLighter: Boolean
    ): Color {
        val opaqueFg = fg.copy(alpha = 1f)
        if (contrastRatio(opaqueFg, bg) >= minRatio) return opaqueFg
        val target = if (preferLighter) Color.White else Color.Black
        val adjustedPrimary = searchToward(opaqueFg, target, bg, minRatio)
        if (contrastRatio(adjustedPrimary, bg) >= minRatio) return adjustedPrimary
        val fallbackTarget = if (preferLighter) Color.Black else Color.White
        return searchToward(opaqueFg, fallbackTarget, bg, minRatio)
    }

    fun ensureMinContrastAcross(
        fg: Color,
        backgrounds: List<Color>,
        minRatio: Double,
        preferLighter: Boolean
    ): Color {
        if (backgrounds.isEmpty()) return fg.copy(alpha = 1f)
        val opaqueFg = fg.copy(alpha = 1f)
        if (backgrounds.all { contrastRatio(opaqueFg, it) >= minRatio }) return opaqueFg
        val target = if (preferLighter) Color.White else Color.Black
        for (step in 1..40) {
            val t = step / 40f
            val candidate = lerpColor(opaqueFg, target, t)
            if (backgrounds.all { contrastRatio(candidate, it) >= minRatio }) return candidate
        }
        val altTarget = if (preferLighter) Color.Black else Color.White
        for (step in 1..40) {
            val t = step / 40f
            val candidate = lerpColor(opaqueFg, altTarget, t)
            if (backgrounds.all { contrastRatio(candidate, it) >= minRatio }) return candidate
        }
        val whiteWorst = backgrounds.minOf { contrastRatio(Color.White, it) }
        val blackWorst = backgrounds.minOf { contrastRatio(Color.Black, it) }
        return if (whiteWorst >= blackWorst) Color.White else Color.Black
    }

    private fun searchToward(start: Color, target: Color, bg: Color, minRatio: Double): Color {
        var lo = 0f
        var hi = 1f
        var best = target
        repeat(18) {
            val mid = (lo + hi) * 0.5f
            val c = lerpColor(start, target, mid)
            if (contrastRatio(c, bg) >= minRatio) {
                best = c
                hi = mid
            } else {
                lo = mid
            }
        }
        return best
    }

    private fun lerpColor(a: Color, b: Color, t: Float): Color {
        val f = t.coerceIn(0f, 1f)
        return Color(
            red = a.red + (b.red - a.red) * f,
            green = a.green + (b.green - a.green) * f,
            blue = a.blue + (b.blue - a.blue) * f,
            alpha = 1f
        )
    }
}

data class SuiteSwitchPalette(
    val checkedThumbColor: Color,
    val checkedTrackColor: Color,
    val checkedBorderColor: Color,
    val checkedIconColor: Color,
    val uncheckedThumbColor: Color,
    val uncheckedTrackColor: Color,
    val uncheckedBorderColor: Color,
    val uncheckedIconColor: Color,
    val disabledCheckedThumbColor: Color,
    val disabledCheckedTrackColor: Color,
    val disabledCheckedBorderColor: Color,
    val disabledUncheckedThumbColor: Color,
    val disabledUncheckedTrackColor: Color,
    val disabledUncheckedBorderColor: Color
)

/**
 * Resolves guaranteed high-contrast off-state & disabled-off colors for [SuiteSwitch] across
 * Light, Studio Dark, Dynamic Material You, and AMOLED Pitch-Black schemes.
 */
fun resolveSuiteSwitchPalette(colorScheme: ColorScheme): SuiteSwitchPalette {
    val isDark = SuiteContrastMath.relativeLuminance(colorScheme.background) < 0.25
    val cardAndSheetSurfaces = listOf(
        colorScheme.background,
        colorScheme.surface,
        colorScheme.surfaceVariant,
        colorScheme.surfaceContainer,
        colorScheme.surfaceContainerHigh
    )

    // Keep unchecked track distinct from cards without blending into borders or thumb.
    val uncheckedTrack = if (isDark) {
        val trackLum = SuiteContrastMath.relativeLuminance(colorScheme.surfaceContainerHighest)
        if (trackLum in 0.015..0.09) colorScheme.surfaceContainerHighest else Color(0xFF283240)
    } else {
        val trackLum = SuiteContrastMath.relativeLuminance(colorScheme.surfaceContainerHighest)
        if (trackLum in 0.58..0.82) colorScheme.surfaceContainerHighest else Color(0xFFD5DFEA)
    }

    val uncheckedBorder = SuiteContrastMath.ensureMinContrastAcross(
        fg = colorScheme.outline.copy(alpha = 1f),
        backgrounds = cardAndSheetSurfaces + uncheckedTrack,
        minRatio = 3.5,
        preferLighter = isDark
    )

    val uncheckedThumb = SuiteContrastMath.ensureMinContrast(
        fg = colorScheme.onSurfaceVariant.copy(alpha = 1f),
        bg = uncheckedTrack,
        minRatio = 4.5,
        preferLighter = isDark
    )

    val disabledUncheckedTrack = uncheckedTrack.copy(alpha = 0.45f)
    val disabledUncheckedBorder = uncheckedBorder.copy(alpha = 0.62f)
    val disabledUncheckedThumb = uncheckedThumb.copy(alpha = 0.62f)

    val checkedTrack = colorScheme.primary
    val checkedThumb = SuiteContrastMath.ensureMinContrast(
        fg = colorScheme.onPrimary.copy(alpha = 1f),
        bg = checkedTrack,
        minRatio = 4.5,
        preferLighter = !isDark
    )

    return SuiteSwitchPalette(
        checkedThumbColor = checkedThumb,
        checkedTrackColor = checkedTrack,
        checkedBorderColor = checkedTrack,
        checkedIconColor = checkedTrack,
        uncheckedThumbColor = uncheckedThumb,
        uncheckedTrackColor = uncheckedTrack,
        uncheckedBorderColor = uncheckedBorder,
        uncheckedIconColor = uncheckedTrack,
        disabledCheckedThumbColor = checkedThumb.copy(alpha = 0.72f),
        disabledCheckedTrackColor = checkedTrack.copy(alpha = 0.38f),
        disabledCheckedBorderColor = checkedTrack.copy(alpha = 0.55f),
        disabledUncheckedThumbColor = disabledUncheckedThumb,
        disabledUncheckedTrackColor = disabledUncheckedTrack,
        disabledUncheckedBorderColor = disabledUncheckedBorder
    )
}

@Composable
fun suiteSwitchColors(
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): SwitchColors {
    val p = resolveSuiteSwitchPalette(colorScheme)
    return SwitchDefaults.colors(
        checkedThumbColor = p.checkedThumbColor,
        checkedTrackColor = p.checkedTrackColor,
        checkedBorderColor = p.checkedBorderColor,
        checkedIconColor = p.checkedIconColor,
        uncheckedThumbColor = p.uncheckedThumbColor,
        uncheckedTrackColor = p.uncheckedTrackColor,
        uncheckedBorderColor = p.uncheckedBorderColor,
        uncheckedIconColor = p.uncheckedIconColor,
        disabledCheckedThumbColor = p.disabledCheckedThumbColor,
        disabledCheckedTrackColor = p.disabledCheckedTrackColor,
        disabledCheckedBorderColor = p.disabledCheckedBorderColor,
        disabledUncheckedThumbColor = p.disabledUncheckedThumbColor,
        disabledUncheckedTrackColor = p.disabledUncheckedTrackColor,
        disabledUncheckedBorderColor = p.disabledUncheckedBorderColor
    )
}

/**
 * Shared high-contrast Material 3 switch wrapper ensuring the Off (unchecked) pill border,
 * track fill, and thumb remain unmistakable across dark, AMOLED, dynamic, and card surfaces.
 */
@Composable
fun SuiteSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: SwitchColors = suiteSwitchColors(),
    interactionSource: MutableInteractionSource? = null
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        thumbContent = thumbContent,
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource
    )
}

@Composable
fun suiteFilterChipColors(
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): SelectableChipColors = FilterChipDefaults.filterChipColors(
    containerColor = colorScheme.surfaceContainerLow,
    labelColor = colorScheme.onSurface,
    iconColor = colorScheme.onSurfaceVariant,
    selectedContainerColor = colorScheme.primaryContainer,
    selectedLabelColor = colorScheme.onPrimaryContainer,
    selectedLeadingIconColor = colorScheme.onPrimaryContainer,
    disabledContainerColor = colorScheme.surfaceContainerLow.copy(alpha = 0.5f),
    disabledLabelColor = colorScheme.onSurface.copy(alpha = 0.45f),
    disabledLeadingIconColor = colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
)

@Composable
fun suiteFilterChipBorder(
    enabled: Boolean,
    selected: Boolean,
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): BorderStroke = FilterChipDefaults.filterChipBorder(
    enabled = enabled,
    selected = selected,
    borderColor = colorScheme.outline,
    selectedBorderColor = colorScheme.primary,
    disabledBorderColor = colorScheme.outline.copy(alpha = 0.48f),
    disabledSelectedBorderColor = colorScheme.primary.copy(alpha = 0.48f),
    borderWidth = 1.dp,
    selectedBorderWidth = 1.5.dp
)

@Composable
fun SuiteFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = suiteFilterChipColors(),
    border: BorderStroke? = suiteFilterChipBorder(enabled = enabled, selected = selected),
    interactionSource: MutableInteractionSource? = null
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors,
        border = border,
        interactionSource = interactionSource
    )
}

@Composable
fun suiteIconToggleButtonColors(
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): IconToggleButtonColors = IconButtonDefaults.iconToggleButtonColors(
    containerColor = Color.Transparent,
    contentColor = colorScheme.onSurfaceVariant,
    disabledContainerColor = Color.Transparent,
    disabledContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
    checkedContainerColor = colorScheme.primaryContainer,
    checkedContentColor = colorScheme.onPrimaryContainer
)

@Composable
fun SuiteIconToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconToggleButtonColors = suiteIconToggleButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit
) {
    IconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource,
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberSuiteModalBottomSheetState(
    skipPartiallyExpanded: Boolean = false,
    confirmValueChange: (SheetValue) -> Boolean = { true }
): SheetState = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = if (skipPartiallyExpanded) {
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    } else {
        setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
    },
    confirmValueChange = confirmValueChange
)

@Composable
fun SuiteSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() }
) {
    val safeSteps = steps.coerceAtLeast(0)
    val state = remember(safeSteps, valueRange) {
        SliderState(value = value, steps = safeSteps, trackRange = valueRange)
    }
    // Critical: Material 3 1.5.0 SliderState.dispatchRawDeltaInternal delegates state.value
    // mutation to unidirectional recomposition whenever onValueChange != null.
    state.value = value

    Slider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource
    )
}

@Composable
fun SuiteRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors()
) {
    val safeSteps = steps.coerceAtLeast(0)
    val state = remember(safeSteps, valueRange) {
        RangeSliderState(
            startValue = value.start,
            endValue = value.endInclusive,
            steps = safeSteps,
            trackRange = valueRange
        )
    }
    state.startValue = value.start
    state.endValue = value.endInclusive

    RangeSlider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors
    )
}
