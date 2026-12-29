package dev.rexile

import dev.rexile.core.ThemeReader
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteThemeTest {
    @Test fun splitThemeWithWrongNonceAndOversizedPaletteIndex() {
        val reader = ThemeReader(42u)
        val data = """${27.toChar()}_rex1;42;{"type":"resize","owner":"client:a"}${27.toChar()}\${27.toChar()}_rex1;41;{"type":"theme","background":"ffffff","foreground":"000000"}${27.toChar()}\${27.toChar()}_rex1;42;{"type":"theme","foreground":"#ffffff","background":"123456","palette":["1=abcdef","255=ffff00"]}${27.toChar()}\"""
        val theme = data.encodeToByteArray().asSequence().mapNotNull { reader.feed(ByteString.of(it)) }.single()
        assertEquals(0xff123456.toInt(), theme.background)
        assertEquals(0xffabcdef.toInt(), theme.ansi[1])
        assertEquals(16, theme.ansi.size)
        assertEquals(0xffffff00.toInt(), theme.extended[255])
        assertEquals("client:a", reader.owner)
    }
}
