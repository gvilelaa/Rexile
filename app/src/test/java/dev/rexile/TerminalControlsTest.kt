package dev.rexile

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.rexile.core.KeyInput
import dev.rexile.core.ServerOs
import dev.rexile.term.Links
import dev.rexile.term.NativeTerminal
import dev.rexile.term.Themes
import dev.rexile.term.contrast
import dev.rexile.ui.BarKey
import dev.rexile.ui.Ink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalControlsTest {
    @Test fun readableKeysEvenOnAProgramsOwnBackground() {
        val custom = listOf(0xFF777777, 0xFF00A000, 0xFFB000C8, 0xFFFF0000, 0xFF80E000).map { it.toInt() }
        val backgrounds = (Themes.builtIn + Themes.library).map { it.background } + custom
        for (back in backgrounds) {
            val ink = Ink(Color(back))
            for (under in listOf(back, ink.chip.toArgb())) {
                assertTrue("key on ${under.toUInt().toString(16)}", contrast(ink.text.toArgb(), under) >= 4.49)
                assertTrue("hint on ${under.toUInt().toString(16)}", contrast(ink.soft.toArgb(), under) >= 4.49)
            }
        }
    }

    @Test fun everyTapAndSwipeUsesAKnownKey() {
        for (key in BarKey.entries) {
            key.key?.let { assertNotNull(it, KeyInput.parse(it)) }
            for (os in ServerOs.entries) key.upOn(os)?.let { assertNotNull(it, KeyInput.parse(it)) }
        }
    }

    @Test fun screenReaderGetsWideCharactersWithNoExtraSpaces() {
        val frame = NativeTerminal.Frame()
        frame.meta[0] = 8
        frame.meta[1] = 2
        fun put(x: Int, y: Int, cp: Int, flags: Int = 0) {
            val cell = frame.index(x, y)
            frame.cells.put(cell, cp)
            frame.cells.put(cell + 3, flags)
        }
        put(0, 0, 0x1f996, NativeTerminal.WIDE)
        put(1, 0, 0, NativeTerminal.SPACER)
        put(2, 0, '!'.code)
        put(0, 1, '界'.code, NativeTerminal.WIDE)
        put(1, 1, 0, NativeTerminal.SPACER)
        put(3, 1, 'x'.code)
        assertEquals("🦖!\n界 x", Links.screenText(frame))
    }
}
