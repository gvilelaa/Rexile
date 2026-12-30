package dev.rexile

import dev.rexile.core.ServerOs
import dev.rexile.data.Settings
import dev.rexile.ui.Screen
import dev.rexile.ui.ShortcutQuery
import dev.rexile.ui.NotificationAccess
import dev.rexile.ui.alertSummary
import dev.rexile.ui.breadcrumb
import dev.rexile.ui.index
import dev.rexile.ui.pageOf
import dev.rexile.ui.searchSettings
import dev.rexile.ui.settingsPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test fun everyDestinationIsReachableByItsOwnName() {
        val entries = settingsPages.values + index
        assertEquals(entries.size, entries.distinctBy { it.title }.size)
        entries.forEach { entry ->
            assertTrue(entry.page in settingsPages)
            assertEquals(entry.title, entry, searchSettings(entry.title).first())
        }
    }

    @Test fun pageNamesQualifyRowsInEitherOrder() {
        assertEquals("Font Size", searchSettings("  TERMINAL   font-size ").first().title)
        assertEquals("Line Height", searchSettings("height terminal line").first().title)
        assertEquals("Trusted servers", searchSettings("ssh known_hosts").first().title)
        assertEquals("Control server", searchSettings("tailscale headscale url").first().title)
        assertEquals("Needs You", searchSettings("approval notifications").first().title)
    }

    @Test fun directDestinationsOutrankKeywordsAndAbbreviations() {
        assertEquals("Terminal", searchSettings("terminal").first().title)
        assertEquals("Themes", searchSettings("theme").first().title)
        assertFalse(searchSettings("theme").any { it.title == "Smooth Cursor Movement" })
        assertEquals("Font", searchSettings("font").first().title)
        assertEquals("Font", searchSettings("fnt").first().title)
        assertEquals("Color Scheme", searchSettings("dark mode").first().title)
        assertEquals("Key Bar Layout", searchSettings("keybar").first().title)
        assertEquals("Keep Connected", searchSettings("battery").first().title)
        assertTrue(searchSettings("attery").isEmpty())
        assertTrue(searchSettings(" --- ").isEmpty())
        assertTrue(searchSettings("no such setting").isEmpty())
    }

    @Test fun resultsPointToTheRightControlAndShowItsParents() {
        val ssh = searchSettings("SSH Keys").first()
        assertEquals(null, ssh.spot)
        assertEquals("Remote Hosts", ssh.breadcrumb())
        assertEquals("Remote Hosts › SSH Keys", searchSettings("fingerprint").first().breadcrumb())
        val repeat = searchSettings("hardware repeat interval").first()
        assertEquals("Key Repeat Interval", repeat.spot)
        assertEquals("Keyboard", repeat.breadcrumb())
        assertEquals("Highlight Opacity", searchSettings("pane transparency").first().spot)
        assertEquals("Blink Speed", searchSettings("cursor blink").first().spot)
        assertEquals("Keyboard › Shortcut Groups", searchSettings("New group").first().breadcrumb())
    }

    @Test fun tabletSelectsTheOwningPageEvenForEditorsAndSecondaryPages() {
        assertEquals("general", pageOf(Screen.Settings()))
        assertEquals("hosts", pageOf(Screen.HostEditor(null)))
        assertEquals("themes", pageOf(Screen.ThemeEditor("Light", false)))
        assertEquals("keyboard", pageOf(Screen.Settings("keybar")))
        assertEquals("developer", pageOf(Screen.Settings("diagnostics")))
        assertEquals("Panes on wide screens", searchSettings("tablet").first().title)
        assertEquals("Hardware keyboard", searchSettings("external keyboard").first().title)
    }

    @Test fun broadSearchIncludesEverySettingOnThePage() {
        val hits = searchSettings("keyboard")
        assertTrue(hits.containsAll(index.filter { it.page == "keyboard" }))
        assertTrue(hits.containsAll(settingsPages.values.filter { it.breadcrumb() == "Keyboard" }))
    }

    @Test fun keyboardSearchAcceptsModifiersSequencesAndPlatformLabels() {
        val keys = listOf("ctrl+shift+p")
        assertTrue(ShortcutQuery("Shift Control P").matches(keys, ServerOs.Linux))
        assertTrue(ShortcutQuery("Ctrl + Shift + P").matches(keys, ServerOs.Mac))
        assertTrue(ShortcutQuery("Ctrl+B > c").matches(listOf("ctrl+b", "c"), ServerOs.Linux))
        assertTrue(ShortcutQuery("Win T").matches(listOf("cmd+t"), ServerOs.Windows))
        assertTrue(ShortcutQuery("⌘ T").matches(listOf("cmd+t"), ServerOs.Mac))
        assertFalse(ShortcutQuery("Ctrl+P").matches(keys, ServerOs.Mac))
    }

    private fun access(vararg blocked: String, enabled: Boolean = true) = NotificationAccess(enabled, {}, {}, blocked.toSet())

    @Test fun alertSummaryOnlyCountsKindsThatCanBeSent() {
        val none = Settings(notifyDone = false, notifyBlocked = false, notifyError = false, notifyTerminal = false)
        assertFalse(alertSummary(none, access()).enabled)
        assertFalse(alertSummary(none, access(enabled = false)).blocked)
        assertEquals("Terminal", alertSummary(Settings(notifyActivity = false), access(Notifier.WAITING)).summary)
        assertTrue(alertSummary(Settings(), access(Notifier.WAITING)).blocked)
        assertEquals("Blocked by Android", alertSummary(none.copy(notifyBlocked = true), access(Notifier.WAITING)).summary)
        assertTrue(alertSummary(Settings(), access(enabled = false)).blocked)
        assertFalse(alertSummary(Settings(), access(Notifier.CONNECTION)).blocked)
    }
}
