package app.kinostash.android.tv

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.Settled
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background

/** The TV's "Sign in with your phone" panel shows a code to type on the phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPairTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule(order = 0) val pictures = app.kinostash.android.PicturesReady()
    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun showsACode() {
        rule.setContent { KinostashTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(app.kinostash.android.ui.Bg)) { PairPanel {} } } }
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeBy(250); rule.waitForIdle(); Thread.sleep(100) }
        val code = (app.kinostash.android.data.TvLink.tvPairing.value as app.kinostash.android.data.TvLink.TvPairing.Waiting).code
        rule.onAllNodesWithText(app.kinostash.android.data.TvLink.pretty(code)).onFirst().assertExists()
        System.getenv("KS_TV_SHOTS")?.let { dir ->
            rule.runOnUiThread {
                val v = rule.activity.window.decorView
                val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
                File(dir).mkdirs(); File(dir, "13-sign-in-with-phone.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}

