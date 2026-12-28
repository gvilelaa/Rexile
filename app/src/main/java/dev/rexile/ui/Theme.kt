package dev.rexile.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.rexile.term.TermTheme
import dev.rexile.term.blend

val LocalTermTheme = staticCompositionLocalOf<TermTheme> { error("No terminal theme") }

val TermTheme.accent: Int get() = if (name.startsWith("Rexile")) ansi[2] else ansi[4]

private fun c(v: Int) = Color(v)

/** Interface colors that follow the terminal theme, so the two never clash. */
private fun tinted(t: TermTheme): ColorScheme {
    val bg = t.background
    val fg = t.foreground
    val accent = t.accent
    return if (t.isDark) {
        darkColorScheme(
            primary = c(accent), onPrimary = c(blend(accent, 0xFF000000.toInt(), 0.82)),
            primaryContainer = c(blend(bg, accent, 0.26)), onPrimaryContainer = c(blend(accent, fg, 0.5)),
            secondary = c(blend(accent, fg, 0.4)), secondaryContainer = c(blend(bg, accent, 0.26)), onSecondaryContainer = c(blend(accent, fg, 0.5)), background = c(bg), onBackground = c(fg),
            surface = c(bg), onSurface = c(fg), surfaceVariant = c(blend(bg, fg, 0.13)), onSurfaceVariant = c(blend(fg, bg, 0.4)),
            surfaceContainerLowest = c(blend(bg, 0xFF000000.toInt(), 0.25)), surfaceContainerLow = c(blend(bg, fg, 0.045)),
            surfaceContainer = c(blend(bg, fg, 0.075)), surfaceContainerHigh = c(blend(bg, fg, 0.11)), surfaceContainerHighest = c(blend(bg, fg, 0.16)),
            outline = c(blend(bg, fg, 0.34)), outlineVariant = c(blend(bg, fg, 0.13)), error = c(t.ansi[1]), onError = Color.Black,
            inverseSurface = c(fg), inverseOnSurface = c(bg), inversePrimary = c(blend(accent, bg, 0.4)),
        )
    } else {
        val page = blend(bg, fg, 0.055)
        lightColorScheme(
            primary = c(accent), onPrimary = Color.White,
            primaryContainer = c(blend(bg, accent, 0.18)), onPrimaryContainer = c(blend(accent, fg, 0.45)),
            secondary = c(blend(accent, fg, 0.4)), secondaryContainer = c(blend(bg, accent, 0.2)), onSecondaryContainer = c(blend(accent, fg, 0.45)), background = c(page), onBackground = c(fg),
            surface = c(page), onSurface = c(fg), surfaceVariant = c(blend(bg, fg, 0.11)), onSurfaceVariant = c(blend(fg, bg, 0.36)),
            surfaceContainerLowest = c(blend(bg, 0xFFFFFFFF.toInt(), 0.75)), surfaceContainerLow = c(blend(bg, 0xFFFFFFFF.toInt(), 0.6)),
            surfaceContainer = c(blend(bg, 0xFFFFFFFF.toInt(), 0.5)), surfaceContainerHigh = c(blend(bg, fg, 0.04)), surfaceContainerHighest = c(blend(bg, fg, 0.1)),
            outline = c(blend(bg, fg, 0.38)), outlineVariant = c(blend(bg, fg, 0.1)), error = c(t.ansi[1]), onError = Color.White,
            inverseSurface = c(fg), inverseOnSurface = c(bg), inversePrimary = c(blend(accent, bg, 0.5)),
        )
    }
}

@Composable
fun RexileTheme(term: TermTheme, dark: Boolean, tint: Boolean, content: @Composable () -> Unit) {
    val base = if (tint && term.isDark == dark) term else dev.rexile.term.Themes.builtIn[if (dark) 0 else 1]
    CompositionLocalProvider(LocalTermTheme provides term) {
        MaterialTheme(
            colorScheme = tinted(base),
            shapes = Shapes(extraSmall = RoundedCornerShape(14.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(30.dp)),
        ) { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content) }
    }
}
