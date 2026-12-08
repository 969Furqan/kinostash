package app.kinostash.desktop

import app.kinostash.android.ui.ReleaseNotes
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    @Test fun cleansMarkdownAndFooter() {
        val body = "## 0.20.5\n\n- **Player: time left.** Tap the time\n  to switch.\n\n---\nWindows installer: signing footer"
        assertEquals("• **Player: time left.** Tap the time to switch.", ReleaseNotes.clean(body))
    }
}
