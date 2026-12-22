package app.kinostash.android.tv

import android.graphics.Bitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import app.kinostash.android.Settled
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The TV app opens, its pages work with the remote (arrow keys and OK only, no touch), and a title
 * page opens and closes. Screenshots go to build/tv-shots when KS_TV_SHOTS is set.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class TvLaunchTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 0) val pictures = app.kinostash.android.PicturesReady()
    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<TvActivity>()

    private fun settle(ms: Long = 2_000) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(250); rule.waitForIdle(); Thread.sleep(100) }
    }

    private fun press(key: Key, times: Int = 1) = repeat(times) {
        rule.onRoot().performKeyInput { pressKey(key) }
        settle(400)
    }

    /** The remote's Back button (the system's back, as on a TV). */
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; settle(800) }

    private fun shot(name: String) {
        val dir = System.getenv("KS_TV_SHOTS") ?: return
        var bmp: Bitmap? = null
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun remoteOnly() {
        // A TV is never in touch mode (the remote drives focus).
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.activityRule.scenario.recreate()
        settle(20_000) // default addons and Home's rows load from the network
        shot("1-home")
        rule.onAllNodesWithText("My List", substring = true).onFirst().assertExists()
        // Into the rows: the header follows the card in focus.
        press(Key.DirectionDown); press(Key.DirectionRight, 2); settle(3_000)
        shot("2-home-rows")
        press(Key.DirectionDown); settle(2_000)
        shot("3-home-row2")
        // Open the focused title.
        press(Key.DirectionCenter); settle(10_000)
        shot("4-detail")
        press(Key.DirectionDown); settle(1_000)
        shot("5-detail-episodes")
        // Other copies panel.
        press(Key.DirectionUp); press(Key.DirectionRight, 2); press(Key.DirectionCenter); settle(10_000)
        shot("6-sources")
        back() // the panel
        back() // the title page
        shot("6b-back-home")
        // The menu: Back opens it; moving through it switches pages.
        back()
        shot("7-menu")
        press(Key.DirectionUp); settle(1_000)
        shot("8-search")
        press(Key.DirectionDown, 2); settle(1_000)
        shot("9-mylist")
        press(Key.DirectionDown); settle(1_000)
        shot("10-settings")
        rule.onAllNodesWithText("Sign in with your phone").onFirst().assertExists()
        // Into the list and down to Manage profiles: its panel opens.
        press(Key.DirectionRight); press(Key.DirectionDown); press(Key.DirectionCenter); settle(1_000)
        shot("11-settings-panel")
        // A second person: "Who's watching?" works with the remote, and picking yourself carries on.
        back() // close the panel
        rule.runOnUiThread { app.kinostash.android.Core.profiles.add("Anna"); app.kinostash.android.ui.ProfileGate.show = true }
        settle(1_500)
        shot("12-whos-watching")
        rule.onAllNodesWithText("Who's watching?").onFirst().assertExists()
        press(Key.DirectionCenter); settle(800) // the current profile is focused: OK carries on
        rule.onAllNodesWithText("Who's watching?").assertCountEquals(0)
    }
}

