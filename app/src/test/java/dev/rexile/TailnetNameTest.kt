package dev.rexile

import dev.rexile.net.tailnetName
import org.junit.Assert.assertEquals
import org.junit.Test

class TailnetNameTest {
    @Test fun usesThePhonesOwnName() {
        assertEquals("rexile-s25-ultra-de-guilherme", tailnetName("S25 Ultra de Guilherme", "SM-S938B"))
        assertEquals("rexile-celular-do-joao", tailnetName("Celular do João", "SM-S938B"))
        assertEquals("rexile-anas-pixel-9", tailnetName("Ana’s Pixel 9", "Pixel 9"))
    }

    @Test fun fallsBackToTheModel() {
        assertEquals("rexile-sm-s938b", tailnetName(null, "SM-S938B"))
        assertEquals("rexile-sm-s938b", tailnetName("我的手机", "SM-S938B"))
        assertEquals("rexile-phone", tailnetName(" ", null))
    }

    @Test fun fitsInAHostname() {
        assertEquals("rexile-" + "a".repeat(55), tailnetName("a".repeat(55) + " bcd", "x"))
    }
}
