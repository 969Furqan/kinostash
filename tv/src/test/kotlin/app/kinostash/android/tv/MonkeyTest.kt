package app.kinostash.android.tv

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.Core
import app.kinostash.android.OddAddon
import app.kinostash.android.Settled
import app.kinostash.android.shown
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.random.Random

/**
 * Random presses on the remote, as Android passes them on (to the window in front, first to what has the focus), with an addon that sends odd
 * things ([OddAddon]). Nothing may crash. What has the focus is always something that can be seen, the arrows get away from it, and
 * Back does something with the first press. Only when asked:
 * KS_MONKEY=<first seed> ./gradlew :tv:testDebugUnitTest --tests '*MonkeyTest*' (KS_MONKEY_MS: for how long, four minutes otherwise).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class MonkeyTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()
    private val did = ArrayDeque<String>()
    private val been = java.util.TreeMap<String, Int>()
    private val thrown = java.util.Collections.synchronizedList(ArrayList<Throwable>())

    private fun round(seed: Int, steps: Int) {
        val r = Random(seed)
        OddAddon(seed).use { odd ->
            val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
            Core.device.prefs("addon_repo").edit().putBoolean("bundled_torrentsdb", true).commit()
            Core.addons.addons.value.toList().forEach(Core.addons::remove)
            kotlinx.coroutines.runBlocking { Core.addons.install(odd.url) }
            app.kinostash.android.data.Connectivity.ask = { true }
            fun step(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); rule.mainClock.advanceTimeBy(ms); rule.waitForIdle() }
            fun on() = runCatching { rule.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.let { c -> (c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()).toString().take(40) } }.getOrNull()
/** The window in front: a dialog's, or the page's. */
            fun window(): android.view.View? { val g = Class.forName("android.view.WindowManagerGlobal"); val views = g.getDeclaredField("mViews").apply { isAccessible = true }.get(g.getMethod("getInstance").invoke(null)) as List<*>; return views.filterIsInstance<android.view.View>().lastOrNull { it.isShown && it.width > 0 } }
            fun send(code: Int, down: Boolean, again: Int = 0) { rule.runOnUiThread { val t = android.os.SystemClock.uptimeMillis(); window()?.dispatchKeyEvent(android.view.KeyEvent(t, t, if (down) android.view.KeyEvent.ACTION_DOWN else android.view.KeyEvent.ACTION_UP, code, again)) } }
            fun key(k: Key) { val c = k.nativeKeyCode; send(c, true); if (r.nextInt(25) == 0) for (n in 1..6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); send(c, true, n) }; send(c, false) }
            /** What has the focus, what can be read, and where that is. */
            fun looks(): String = rule.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString { "${it.boundsInRoot}" } + rule.shown() + rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes().take(12).joinToString { "${it.positionInRoot}" }
            /** Something with words or a picture on it, and not the frame around everything. */
            fun seen(): Boolean {
                val f = rule.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull() ?: return false; val b = f.boundsInRoot
                fun says(n: androidx.compose.ui.semantics.SemanticsNode): Boolean = listOf(SemanticsProperties.Text, SemanticsProperties.ContentDescription, SemanticsProperties.EditableText, SemanticsProperties.ProgressBarRangeInfo).any { n.config.contains(it) } || n.children.any(::says)
                return b.width > 0 && b.height > 0 && (b.width < 1_850 || b.height < 1_000) && says(f)
            }
            odd.calm = seed % 2 == 0
            var main = ActivityScenario.launch<TvActivity>(Intent(ctx, TvActivity::class.java)); var lost = 0
            var player: ActivityScenario<TvPlayerActivity>? = null; var playerSteps = 0
            Thread.setDefaultUncaughtExceptionHandler { _, e -> thrown += e }
            try {
                repeat(steps) { n ->
                    val what = r.nextInt(100)
                    val k = when { what < 22 -> Key.DirectionDown; what < 40 -> Key.DirectionRight; what < 52 -> Key.DirectionLeft; what < 66 -> Key.DirectionUp; what < 86 -> Key.DirectionCenter; what < 95 -> Key.Back; else -> listOf(Key.MediaPlayPause, Key.MediaNext, Key.MediaRewind, Key.A, Key.Spacebar, Key.Menu, Key.Enter, Key.Tab)[r.nextInt(8)] }
                    did += "${android.view.KeyEvent.keyCodeToString(k.nativeKeyCode).removePrefix("KEYCODE_")} on ${on()}"; while (did.size > 25) did.removeFirst()
                    val before = if (k == Key.Back) looks() else ""
                    key(k)
                    step(listOf(16L, 100L, 100L, 400L, 1_500L)[r.nextInt(5)]); if (n % 6 == 0) Thread.sleep(25)
                    thrown.firstOrNull()?.let { throw it }
                    var gone = false; main.onActivity { gone = it.isFinishing }
                    if (gone) { did += "(left the app, opened again)"; main.close(); main = ActivityScenario.launch(Intent(ctx, TvActivity::class.java)); step(1_500); lost = 0; return@repeat }
                    if (k == Key.Back && looks() == before) { step(1_500); var over = false; player?.onActivity { over = it.isFinishing }; main.onActivity { over = over || it.isFinishing }; if (!over && looks() == before) throw AssertionError("Back did nothing (${rule.shown()})") }
                    // Now and then: can what has the focus be seen? If not, the arrows get to something, or (a page that's loading) Back does, with one press.
                    // (In the player without its buttons it's the film.)
                    fun film() = player != null && !rule.shown().contains("Audio & subtitles")
                    if (n % 9 == 0 && !film() && !seen()) {
                        step(2_000)
                        val was = rule.onAllNodes(isFocused()).printToString(3).take(500)
                        if (!film() && !seen()) for (a in listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionUp, Key.DirectionLeft)) { key(a); step(300) }
                        fun over(): Boolean { var o = false; player?.onActivity { o = it.isFinishing }; main.onActivity { o = o || it.isFinishing }; return o }
                        if (!over() && !film() && !seen()) { key(Key.Back); step(1_500); did += "(looked for something to see, then Back)"; if (!over() && !film() && !seen()) throw AssertionError("What has the focus can't be seen, and neither the arrows nor Back help: $was (${rule.shown()})") }
                    }
                    // Nothing has the focus: the remote does nothing.
                    if (on() == null && rule.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) lost++ else lost = 0
                    if (lost == 3) { step(3_000); if (rule.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) throw AssertionError("Nothing has the focus (${rule.shown()})") }
                    on()?.let { been[it] = (been[it] ?: 0) + 1 }; if (player != null) been["PLAYER"] = (been["PLAYER"] ?: 0) + 1
                    if (player == null) shadowOf(ctx).nextStartedActivity?.let { i -> if (i.component?.className?.endsWith("TvPlayerActivity") == true) { did += "PLAYER"; player = ActivityScenario.launch(i); playerSteps = 60 } }
                    else if (--playerSteps < 0 || runCatching { var f = false; player!!.onActivity { f = it.isFinishing }; f }.getOrDefault(true)) { did += "PLAYER CLOSED"; runCatching { player!!.close() }; player = null; while (shadowOf(ctx).nextStartedActivity != null) Unit }
                }
                println("BEEN seed $seed: ${been.size} places, player ${been["PLAYER"]}")
            } finally { runCatching { player?.close() }; runCatching { main.close() } }
        }
    }

    @Test fun monkey() {
        org.junit.Assume.assumeTrue(System.getenv("KS_MONKEY") != null)
        // Nothing of this goes out into the world (groups, sign-ins).
        for (p in listOf("http", "https")) { System.setProperty("$p.proxyHost", "127.0.0.1"); System.setProperty("$p.proxyPort", "1") }
        System.setProperty("http.nonProxyHosts", "127.0.0.1|localhost")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val from = System.getenv("KS_MONKEY")!!.toInt(); val began = System.currentTimeMillis()
        for (seed in from until from + 40) {
            if (System.currentTimeMillis() - began > (System.getenv("KS_MONKEY_MS")?.toLong() ?: 240_000L)) break
            did.clear()
            try { round(seed, 220); println("MONKEY seed $seed ok, last: ${did.takeLast(3)}") } catch (e: Throwable) {
                println("MONKEY seed $seed FAILED after ${did.joinToString("\n    ")}\n$e\n" + e.stackTrace.filter { "kinostash" in it.className || "androidx.compose.foundation" in it.className }.take(14).joinToString("\n    ") + "\nCAUSE " + e.cause + e.cause?.stackTrace?.filter { "kinostash" in it.className }?.take(8))
                throw e
            }
        }
    }
}
