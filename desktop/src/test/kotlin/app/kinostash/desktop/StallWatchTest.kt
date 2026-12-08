package app.kinostash.desktop

import app.kinostash.android.player.StallWatch
import app.kinostash.android.player.StallWatch.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class StallWatchTest {
    private var t = 0L
    private val w = StallWatch { t }

    /** Feed [secs] one-second samples; return the actions that weren't NONE. */
    private fun run(secs: Int, buffering: Boolean, speed: Long) = (1..secs).mapNotNull {
        t += 1000; w.sample(buffering, speed).takeIf { it != Action.NONE }
    }

    @Test fun reconnectsOnceAfterFifteenSecondsStalled() {
        assertEquals(emptyList<Action>(), run(14, true, 0))
        assertEquals(listOf(Action.RECONNECT), run(2, true, 0))
    }

    @Test fun suggestsAnotherCopyWhenReconnectingDidNotHelp() {
        run(16, true, 0) // reconnect
        assertEquals(emptyList<Action>(), run(19, true, 0))
        assertEquals(Action.SUGGEST_SWITCH, run(2, true, 0).first())
    }

    @Test fun slowButMovingIsNotAStall() {
        assertEquals(emptyList<Action>(), run(60, true, 64 * 1024))
    }

    @Test fun playingResetsTheTimer() {
        run(10, true, 0); run(5, false, 0)
        assertEquals(emptyList<Action>(), run(14, true, 0))
    }

    @Test fun aLongStretchOfPlaybackAllowsAnotherReconnect() {
        run(16, true, 0) // reconnect
        run(6 * 60, false, 0) // plays fine for six minutes
        assertEquals(listOf(Action.RECONNECT), run(16, true, 0))
    }

    @Test fun statusSaysWhatIsHappening() {
        assertEquals("Waiting for data · 2 people connected", StallWatch.status(2, 0, stalled = true))
        assertEquals("Finding people sharing this…", StallWatch.status(0, 0, stalled = false))
    }
}
