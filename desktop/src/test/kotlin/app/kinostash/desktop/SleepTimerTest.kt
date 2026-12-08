package app.kinostash.desktop

import app.kinostash.android.player.SleepTimer
import org.junit.After
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class SleepTimerTest {
    @After fun off() = SleepTimer.cancel()

    @Test fun timedSleepFiresOnceWhenDue() {
        SleepTimer.setMinutes(30, now = 0)
        assertFalse(SleepTimer.consumeIfDue(now = 29 * 60_000L))
        assertTrue(SleepTimer.consumeIfDue(now = 30 * 60_000L))
        assertFalse(SleepTimer.consumeIfDue(now = 31 * 60_000L))
        assertNull(SleepTimer.mode.value)
    }

    @Test fun labelsRoundUpToTheMinute() {
        SleepTimer.setMinutes(90, now = 0)
        assertEquals("Sleep in 1h 30m", SleepTimer.label(now = 0))
        assertEquals("Sleep in 1m", SleepTimer.label(now = 89 * 60_000L + 1))
        SleepTimer.setEndOfEpisode()
        assertEquals("Stops after this episode", SleepTimer.label())
    }

    @Test fun endOfEpisodeStopsOnceAndNeverFiresAsTimed() {
        SleepTimer.setEndOfEpisode()
        assertTrue(SleepTimer.stopsAfterEpisode)
        assertFalse(SleepTimer.consumeIfDue(now = Long.MAX_VALUE))
        assertTrue(SleepTimer.consumeEndOfEpisode())
        assertFalse(SleepTimer.consumeEndOfEpisode())
    }
}
