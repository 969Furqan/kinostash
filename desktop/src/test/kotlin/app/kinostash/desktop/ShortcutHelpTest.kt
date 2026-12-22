package app.kinostash.desktop

import app.kinostash.desktop.ui.DesktopShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutHelpTest {
    @Test fun listsEverySectionInCtrlNumberOrder() {
        val help = DesktopShortcuts.help().toMap()
        assertEquals("Home", help["Ctrl+1"])
        assertEquals("Settings", help["Ctrl+${DesktopShortcuts.sections.size}"])
        assertTrue(help.keys.any { "F1" in it })
        assertTrue("Ctrl+V" in help)
    }
}
