package app.kinostash.desktop

import app.kinostash.android.ui.Appearance
import app.kinostash.android.ui.Motion
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReduceMotionTest {
    @Test fun reduceMotionSwapsSlidesForAFade() {
        val before = Appearance.reduceMotion
        try {
            Appearance.reduceMotion = false
            val moving = Motion.forward().targetContentEnter.toString()
            Appearance.reduceMotion = true
            val calm = Motion.forward().targetContentEnter.toString()
            assertNotEquals(moving, calm)
            assert(calm.contains("Slide - null")) { calm }
            assert(!moving.contains("Slide - null")) { moving }
        } finally { Appearance.reduceMotion = before }
    }
}
