package app.kinostash.android

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.player.TrackMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The player UI composes and its gestures and menus work without crashing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerUiTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()

    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(200); rule.waitForIdle(); Thread.sleep(50) }
    }

    @Test
    fun controlsAndGestures() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val stream = StreamItem("Test", "Direct", "test", null, null, "http://127.0.0.1:9/none.mp4", emptyList(), null)
        runCatching {
            PlayerActivity.start(ctx.applicationContext, PlayRequest(stream, "Test video", "movie", "tt0000001", "tt0000001", "Test", null, null))
        }
        ActivityScenario.launch(PlayerActivity::class.java).use {
            settle(2_000)
            rule.mainClock.autoAdvance = false
            rule.onRoot().performTouchInput { doubleClick(centerRight) }
            rule.mainClock.advanceTimeBy(400)
            rule.onRoot().performTouchInput { click(centerRight) }   // a further tap keeps accumulating
            rule.mainClock.advanceTimeBy(400)
            val step = Core.settings.seekStepSec
            rule.onAllNodesWithText("+${step * 2}s").onFirst().assertExists() // e.g. "+20s" bubble
            rule.mainClock.autoAdvance = true
            settle(1_200)
            rule.onRoot().performTouchInput { doubleClick(centerLeft) }; settle(1_200)
            rule.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = top + bottom * 0.2f) }; settle(300)
            rule.onRoot().performTouchInput { click(center) }; settle(300) // show controls
            for (desc in listOf("Subtitles", "Audio", "Speed", "Quality and source")) {
                val icon = rule.onAllNodesWithContentDescription(desc)
                if (icon.fetchSemanticsNodes().isNotEmpty()) icon.onFirst().performClick()
                else { // a narrow screen keeps the rarer actions in the More menu
                    rule.onAllNodesWithContentDescription("More").onFirst().performClick(); settle(300)
                    rule.onAllNodesWithText(desc).onFirst().performClick()
                }
                settle(1_500)
                rule.onAllNodesWithText("Close").onFirst().performClick(); settle(300)
                rule.onRoot().performTouchInput { click(center) }; settle(300)
            }
            // Subtitle style panel: opens over the video, sliders/swatches render, Reset and Done work.
            rule.onAllNodesWithContentDescription("Subtitles").onFirst().performClick(); settle(800)
            rule.onAllNodesWithText("Style: size, colour, position, width…").onFirst().performClick(); settle(800)
            rule.onAllNodesWithText("Subtitle style").onFirst().assertExists()
            rule.onAllNodesWithText("Width").onFirst().assertExists()
            rule.onAllNodesWithText("Left / right").onFirst().assertExists()
            rule.onAllNodesWithText("Reset").onFirst().performClick(); settle(300)
            rule.onAllNodesWithText("Done").onFirst().performClick(); settle(300)
            // Sideways swipe to seek doesn't crash.
            rule.onRoot().performTouchInput { swipeRight(startX = left + width * 0.2f, endX = left + width * 0.7f) }; settle(500)
        }
    }

    /** While it plays: the button says which quality is on, and another one is a tap away. */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun anotherQualityIsATapAway() {
        val addons = FakeAddons()
        addons.streams("Quick").has("movie", "tt0000003", "Quick 4K" to 2, "Quick 1080p" to 300, "Quick 720p A" to 30, "Quick 720p B" to 200)
        addons.streams("Down").down = true
        addons.install()
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val stream = StreamItem("Test", "Direct 1080p", "", null, null, "http://127.0.0.1:9/none.mp4", emptyList(), null)
        runCatching { PlayerActivity.start(ctx.applicationContext, PlayRequest(stream, "Test video", "movie", "tt0000003", "tt0000003", "Test", null, null)) }
        ActivityScenario.launch(PlayerActivity::class.java).use { scenario ->
            lateinit var a: PlayerActivity
            scenario.onActivity { a = it }
            fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            fun until(what: String, ok: () -> Boolean) {
                val end = System.currentTimeMillis() + 15_000
                while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); settle(100) }
            }
            fun quality(name: String) = rule.onNode(isSelectable() and hasText(name))
            until("the button") {
                if (!there("1080p")) { rule.onRoot().performTouchInput { click(center) }; settle(300) }
                rule.onAllNodesWithContentDescription("Quality and source").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue("it says which quality is on", there("1080p"))
            rule.onAllNodesWithContentDescription("Quality and source").onFirst().performClick()
            until("the qualities, and who didn't answer") { there("All copies") && (there("Down hasn't answered yet") || there("Down didn't answer")) }
            quality("4K").assertIsNotSelected().assert(hasText("2 GB · few sources"))
            quality("1080p").assertIsSelected()
            quality("720p").performClick()
            until("the best shared 720p") { a.source.value?.name == "Quick 720p B" }
            assertFalse(there("All copies"))
            assertEquals(QualityPref.of(VideoQuality.P720), TrackMemory.quality("tt0000003"))
        }
        addons.close()
    }

    /** Locked, Back shows Unlock instead of leaving; swipes from the screen's edge are the phone's own; the picture's shape is kept. */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun lockEdgesAndTheShapeOfThePicture() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val stream = StreamItem("Test", "Direct", "test", null, null, "http://127.0.0.1:9/none.mp4", emptyList(), null)
        runCatching { PlayerActivity.start(ctx.applicationContext, PlayRequest(stream, "Test video", "movie", "tt0000002", "tt0000002", "Test", null, null)) }
        ActivityScenario.launch(PlayerActivity::class.java).use { scenario ->
            lateinit var a: PlayerActivity
            scenario.onActivity { a = it }
            fun swipe(fromY: Float) { rule.onRoot().performTouchInput { swipe(Offset(width * 0.25f, fromY), Offset(width * 0.25f, height * 0.5f), 300) }; settle(300) }
            settle(1_000)
            a.setBrightness(0.5f)
            var height = 0f
            rule.onRoot().performTouchInput { height = this.height.toFloat() }
            swipe(height - 4); swipe(4f)
            assertEquals("from the edges", 0.5f, a.brightness(), 0.001f)
            swipe(height * 0.85f)
            assertTrue("from inside", a.brightness() > 0.6f)

            if (rule.onAllNodesWithContentDescription("Fit").fetchSemanticsNodes().isEmpty()) { rule.onRoot().performTouchInput { click(center) }; settle(400) }
            rule.onAllNodesWithContentDescription("Fit").onFirst().performClick(); settle(200)
            assertEquals(TrackMemory.CROP, TrackMemory.fit("tt0000002"))
            rule.onAllNodesWithContentDescription("Fit").onFirst().performClick(); settle(200)
            assertEquals(TrackMemory.STRETCH, TrackMemory.fit("tt0000002"))

            rule.onAllNodesWithContentDescription("Lock screen").onFirst().performClick(); settle(3_500)
            rule.onAllNodesWithText("Tap to unlock", substring = true).fetchSemanticsNodes().let { assertTrue("the hint goes", it.isEmpty()) }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle(300)
            assertFalse("still here", a.isFinishing)
            rule.onAllNodesWithText("Tap to unlock", substring = true).onFirst().performClick(); settle(500)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle(300)
            assertTrue("unlocked, Back leaves", a.isFinishing)
        }
    }
}
