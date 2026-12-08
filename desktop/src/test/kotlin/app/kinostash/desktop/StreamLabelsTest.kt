package app.kinostash.desktop

import app.kinostash.android.data.StreamLabels
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class StreamLabelsTest {
    @Test fun qualityNames() {
        assertEquals("4K", StreamLabels.quality("2160p"))
        assertEquals("1080p", StreamLabels.quality("1080P"))
        assertNull(StreamLabels.quality(null))
    }

    @Test fun healthFromSeeds() {
        assertEquals("Fast · 596 seeds", StreamLabels.healthLabel(596))
        assertEquals("Good · 20 seeds", StreamLabels.healthLabel(20))
        assertEquals("Slow · 7 seeds", StreamLabels.healthLabel(7))
        assertEquals("Few sources · 1 seed", StreamLabels.healthLabel(1))
        assertNull(StreamLabels.healthLabel(null))
    }
}
