package dev.rexile

import dev.rexile.ui.Hinted.Kind
import dev.rexile.ui.Hints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HintsTest {
    private fun kind(t: String) = Hints.address(t)?.kind

    @Test fun saysWhatAnAddressIs() {
        assertEquals(Kind.Tailnet, kind("studio-rex.tail1234.ts.net"))
        assertEquals(Kind.Tailnet, kind("https://studio-rex.tail1234.ts.net"))
        assertEquals(Kind.Tailnet, kind("100.101.102.103"))
        assertEquals(Kind.Local, kind("192.168.1.20:7297"))
        assertEquals(Kind.Local, kind("172.20.0.4"))
        assertEquals(Kind.Local, kind("studio.local"))
        assertEquals(Kind.Web, kind("172.40.0.4"))
        assertEquals(Kind.Web, kind("https://rex.example.com"))
        assertEquals(Kind.Name, kind("studio"))
        assertEquals(Kind.Doubt, kind("http://127.0.0.1:7297"))
        assertEquals(Kind.Doubt, kind("localhost"))
        assertEquals(Kind.Link, kind("rex://pair?url=https://studio.ts.net&n=studio"))
    }

    @Test fun findsALoginWhereAnAddressGoes() {
        assertEquals("gv@studio", Hints.address("gv@studio")?.ssh)
        assertEquals("ssh gv@studio -p 2222", Hints.address("ssh gv@studio -p 2222")?.ssh)
        assertNull(Hints.address("https://gv@studio.example.com")?.ssh)
    }

    @Test fun keepsQuietWhileThereIsNothingToSay() {
        for (t in listOf("", "s", "http://", "rex://", "a b c")) assertNull(t, Hints.address(t))
        for (t in listOf("", "g", "gv@")) assertNull(t, Hints.login(t))
    }

    @Test fun readsALogin() {
        assertEquals("Signs in to studio as gv.", Hints.login("gv@studio")?.text)
        assertEquals("Signs in to studio as gv, on port 2222.", Hints.login("ssh gv@studio -p 2222")?.text)
        assertEquals(Kind.Doubt, Hints.login("studio")?.kind)
    }

    @Test fun hasAdviceForWhatGoesWrong() {
        fun silence(ssh: Boolean) = Hints.advice("Nothing answered at that address.", ssh, tailnet = true, byRules = false).also { assertEquals(3, it.size) }
        assertTrue(silence(ssh = false).any { "rex server start" in it })
        assertTrue(silence(ssh = true).none { "rex server start" in it })
        assertTrue(Hints.advice("Something new", ssh = false, tailnet = false, byRules = false).isNotEmpty())
    }
}
