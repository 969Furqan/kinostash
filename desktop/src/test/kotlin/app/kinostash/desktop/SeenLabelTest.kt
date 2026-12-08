package app.kinostash.desktop

import app.kinostash.android.ui.SeenLabel
import org.junit.Test
import org.junit.Assert.assertEquals

class SeenLabelTest {
    private val now = 1_000L * 86_400_000
    @Test fun relativeTimes() {
        assertEquals("online", SeenLabel.of(now - 60_000, now))
        assertEquals("seen 12m ago", SeenLabel.of(now - 12 * 60_000, now))
        assertEquals("seen 3h ago", SeenLabel.of(now - 3 * 3_600_000, now))
        assertEquals("seen yesterday", SeenLabel.of(now - 30 * 3_600_000L, now))
        assertEquals("seen 4 days ago", SeenLabel.of(now - 4 * 86_400_000L, now))
    }
}
