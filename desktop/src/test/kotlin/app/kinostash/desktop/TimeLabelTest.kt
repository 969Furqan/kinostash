package app.kinostash.desktop

import app.kinostash.android.player.TimeLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeLabelTest {
    @Test fun cyclesLengthLeftAndEnd() {
        // Start from "length", whatever was chosen before.
        repeat(3) { if (TimeLabel.text(0, 60_000).startsWith("1:00")) return@repeat; TimeLabel.next() }
        assertEquals("1:02:03", TimeLabel.text(0, 3_723_000))
        TimeLabel.next()
        assertEquals("−5:00", TimeLabel.text(50 * 60_000L, 60 * 60_000L, speed = 2f)) // 10 min left at 2×
        TimeLabel.next()
        assertTrue(TimeLabel.text(0, 60_000).startsWith("Ends "))
        TimeLabel.next()
    }
}
