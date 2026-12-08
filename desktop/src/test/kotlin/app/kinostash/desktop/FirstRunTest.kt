package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.ui.FirstRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunTest {
    @Test fun suggestsTheDeviceLanguageWhenKnown() {
        assertEquals("ur", FirstRun.suggestedLanguage("ur"))
        assertEquals("en", FirstRun.suggestedLanguage("xx"))
        assertEquals("en", FirstRun.suggestedLanguage(""))
    }

    @Test fun welcomesOnlyNewDevicesAndOnlyOnce() {
        Core.init(TestPlatform("firstrun"))
        assertTrue(FirstRun.shouldWelcome())
        FirstRun.done()
        assertFalse(FirstRun.shouldWelcome())
    }
}
