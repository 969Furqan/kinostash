package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.desktop.ui.BoardPage
import app.kinostash.desktop.ui.DesktopNav
import org.junit.Assume.assumeTrue
import org.junit.Test
import javax.swing.SwingUtilities

/** Opt-in (KS_SCROLL=1, or "plain" for as it was before 1.27.0): how long each frame takes while Home is scrolled with the wheel, in a program that has just begun. */
class ScrollTimingCheck {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun home() {
        assumeTrue(System.getenv("KS_SCROLL") != null)
        app.kinostash.desktop.ui.InThePauses.use(System.getenv("KS_SCROLL") != "plain")
        FakeAddons().use { addons ->
            Core.init(TestPlatform("scrolltime")); app.kinostash.android.downloads.OfflineDownloads.init()
            val n = 16
            val a = addons.addon("Many", """{"resources":["catalog"],"catalogs":[${(1..n).joinToString(",") { """{"type":"movie","id":"many$it","name":"Row $it"}""" }}]}""")
            for (i in 1..n) a.answer("/catalog/movie/many$i.json", """{"metas":[${(1..40).joinToString(",") { """{"id":"tt99$i$it","type":"movie","name":"The film with the number $it in row $i","releaseInfo":"20${it % 25 + 10}"}""" }}]}""")
            addons.install()
            val nav = DesktopNav(); val took = ArrayList<Double>(); var t = 0L
            lateinit var scene: ImageComposeScene
            fun frame(): Double {
                var ms = 0.0
                SwingUtilities.invokeAndWait { val s = System.nanoTime(); scene.render(t); ms = (System.nanoTime() - s) / 1e6 }
                t += 16_000_000; val left = 16 - ms; if (left > 0) Thread.sleep(left.toLong()); return ms
            }
            SwingUtilities.invokeAndWait { scene = ImageComposeScene(1300, 800, Density(1f), kotlinx.coroutines.Dispatchers.Unconfined) { KinostashTheme { Box(Modifier.fillMaxSize()) { BoardPage(nav) } } } }
            repeat(150) { frame() }
            fun pass(what: String, by: Float) {
                took.clear()
                repeat(45) {
                    SwingUtilities.invokeAndWait { scene.sendPointerEvent(PointerEventType.Scroll, Offset(600f, 500f), Offset(0f, by)) }
                    repeat(6) { took += frame() }
                }
                took.sort(); fun q(x: Double) = "%.1f".format(took[((took.size - 1) * x).toInt()])
                println("RESULT $what: ${took.size} frames: half under ${q(.5)} ms, 90% under ${q(.9)}, 99% under ${q(.99)}, the longest ${q(1.0)}; ${took.count { it > 16 }} over 16 ms, ${took.count { it > 33 }} over 33")
            }
            pass("the first time down", 1f); pass("up again", -1f); pass("down again", 1f)
            SwingUtilities.invokeAndWait { scene.close() }; app.kinostash.desktop.ui.InThePauses.use(false)
        }
    }
}
