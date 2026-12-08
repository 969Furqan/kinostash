package app.kinostash.desktop

import app.kinostash.android.player.TrackMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedMemoryTest {
    @Test fun onlyNonNormalSpeedsInRangeAreKept() {
        assertEquals(1.25f, TrackMemory.validSpeed(1.25f))
        assertEquals(0.5f, TrackMemory.validSpeed(0.5f))
        assertNull(TrackMemory.validSpeed(1f))
        assertNull(TrackMemory.validSpeed(1.005f))
        assertNull(TrackMemory.validSpeed(10f))
        assertNull(TrackMemory.validSpeed(0f))
    }
}
