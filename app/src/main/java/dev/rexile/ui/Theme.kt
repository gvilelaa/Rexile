package dev.rexile.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.rexile.R
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import dev.rexile.term.blend

val LocalTermTheme = staticCompositionLocalOf<TermTheme> { error("No terminal theme") }
val LocalTokens = staticCompositionLocalOf<Tokens> { error("No design tokens") }

/** The design tokens on screen. */
val rx: Tokens @Composable get() = LocalTokens.current

val TermTheme.accent: Int get() = when {
    name.startsWith("Rexile") -> cursor
    name.startsWith("Fern") -> ansi[2]
    else -> ansi[4]
}

/**
 * The app's colors by role. All of them come from the terminal theme, so the app around a terminal always
 * looks like a part of it. The shares follow the proportions between Rex's own surfaces.
 */
@Immutable
class Tokens(t: TermTheme) {
    private val bg = t.background
    private val fg = t.foreground
    private fun c(v: Int) = Color(v)
    private fun mix(share: Double) = c(blend(bg, fg, share))
    private fun pick(dark: Double, light: Double) = mix(if (isDark) dark else light)

    val isDark = t.isDark

    /** Behind everything. */
    val page = if (isDark) c(blend(bg, 0xFF000000.toInt(), 0.26)) else mix(0.075)

    /** The terminal's own background. */
    val surface = c(bg)

    /** Groups of rows on the page. */
    val card = if (isDark) mix(0.032) else c(blend(bg, 0xFFFFFFFF.toInt(), 0.7))

    /** What floats over other things: bars, buttons, menus and sheets. */
    val raised = if (isDark) mix(0.078) else c(blend(bg, 0xFFFFFFFF.toInt(), 0.85))
    val control = pick(0.125, 0.055)
    val pressed = pick(0.19, 0.125)
    val strokeSubtle = pick(0.115, 0.1)
    val stroke = pick(0.245, 0.2)
    val content = c(fg)
    val secondary = pick(0.6, 0.68)
    val tertiary = pick(0.42, 0.52)
    val accent = c(t.accent)
    val onAccent = if (TermTheme.luminance(t.accent) > 0.55) Color(0xFF0D1117) else Color.White
    val accentSoft = c(blend(bg, t.accent, if (isDark) 0.2 else 0.12))
    val danger = c(t.ansi[1])
    val dangerSoft = c(blend(bg, t.ansi[1], if (isDark) 0.17 else 0.11))
    val success = c(t.ansi[2])
    val warning = c(t.ansi[3])
    val warningSoft = c(blend(bg, t.ansi[3], if (isDark) 0.17 else 0.13))
}

private fun scheme(t: Tokens): ColorScheme {
    val base = if (t.isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = t.accent, onPrimary = t.onAccent, primaryContainer = t.accentSoft, onPrimaryContainer = t.accent,
        secondary = t.secondary, onSecondary = t.page, secondaryContainer = t.accentSoft, onSecondaryContainer = t.accent,
        tertiary = t.accent, onTertiary = t.onAccent, tertiaryContainer = t.accentSoft, onTertiaryContainer = t.accent,
        background = t.page, onBackground = t.content, surface = t.page, onSurface = t.content, surfaceVariant = t.control, onSurfaceVariant = t.secondary, surfaceTint = t.accent,
        surfaceDim = t.page, surfaceBright = t.raised, surfaceContainerLowest = t.page, surfaceContainerLow = t.card, surfaceContainer = t.raised, surfaceContainerHigh = t.raised, surfaceContainerHighest = t.pressed,
        outline = t.tertiary, outlineVariant = t.strokeSubtle, error = t.danger, onError = if (t.isDark) Color(0xFF0D1117) else Color.White, errorContainer = t.dangerSoft, onErrorContainer = t.danger,
        inverseSurface = t.content, inverseOnSurface = t.page, inversePrimary = t.accent, scrim = Color.Black,
    )
}

@OptIn(ExperimentalTextApi::class)
private fun inter(opticalSize: Float) = FontFamily(
    listOf(400, 500, 600, 700).map { w ->
        Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.Setting("opsz", opticalSize)))
    },
)

private val textFamily = inter(14f)
private val displayFamily = inter(32f)

/** Tight, quiet type: weight and gray do the work that size and color do elsewhere. */
private val type = run {
    fun s(size: Int, line: Int, weight: Int, track: Double, family: FontFamily = textFamily) = TextStyle(
        fontFamily = family, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), letterSpacing = track.em,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    Typography(
        displayLarge = s(44, 48, 500, -0.035, displayFamily), displayMedium = s(38, 42, 500, -0.035, displayFamily), displaySmall = s(32, 37, 500, -0.032, displayFamily),
        headlineLarge = s(30, 35, 500, -0.03, displayFamily), headlineMedium = s(27, 32, 500, -0.03, displayFamily), headlineSmall = s(23, 28, 500, -0.026, displayFamily),
        titleLarge = s(20, 25, 600, -0.022, displayFamily), titleMedium = s(17, 22, 600, -0.016), titleSmall = s(15, 20, 600, -0.012),
        bodyLarge = s(16, 21, 400, -0.013), bodyMedium = s(14, 19, 400, -0.008), bodySmall = s(13, 18, 400, -0.005),
        labelLarge = s(15, 20, 500, -0.01), labelMedium = s(12, 16, 500, -0.003), labelSmall = s(11, 14, 500, 0.0),
    )
}

val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

@Composable
fun RexileTheme(term: TermTheme, dark: Boolean, tint: Boolean, content: @Composable () -> Unit) {
    val base = if (tint && term.isDark == dark) term else Themes.builtIn[if (dark) 0 else 1]
    val tokens = remember(base) { Tokens(base) }
    CompositionLocalProvider(LocalTermTheme provides term, LocalTokens provides tokens, LocalMotion provides motionEnabled()) {
        MaterialTheme(
            colorScheme = remember(tokens) { scheme(tokens) }, typography = type,
            shapes = Shapes(extraSmall = RoundedCornerShape(16.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp)),
        ) { CompositionLocalProvider(LocalContentColor provides tokens.content, LocalTextStyle provides type.bodyLarge, content = content) }
    }
}
