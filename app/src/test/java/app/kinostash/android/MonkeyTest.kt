package app.kinostash.android

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.random.Random

/**
 * Random taps, swipes and typing, with an addon that sends odd things ([OddAddon]): nothing may crash. Only when asked:
 * KS_MONKEY=<first seed> ./gradlew :app:testReleaseUnitTest --tests '*MonkeyTest*' (KS_MONKEY_MS: for how long, four minutes otherwise).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonkeyTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()
    private val did = ArrayDeque<String>()
    private val been = java.util.TreeMap<String, Int>()
    private val thrown = java.util.Collections.synchronizedList(ArrayList<Throwable>())
    private fun SemanticsNode.says() = ((config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: "") + (config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: "")).replace('\n', ' ').take(45)

    private fun round(seed: Int, steps: Int) {
        val r = Random(seed)
        OddAddon(seed).use { odd ->
            val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
            Core.device.prefs("addon_repo").edit().putBoolean("bundled_torrentsdb", true).commit()
            Core.addons.addons.value.toList().forEach(Core.addons::remove)
            kotlinx.coroutines.runBlocking { Core.addons.install(odd.url) }
            app.kinostash.android.data.Connectivity.ask = { true }
            odd.calm = seed % 2 == 0
            fun step(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); rule.mainClock.advanceTimeBy(ms); rule.waitForIdle() }
            fun pick(m: SemanticsMatcher): Pair<androidx.compose.ui.test.SemanticsNodeInteraction, String>? {
                val all = rule.onAllNodes(m); val nodes = runCatching { all.fetchSemanticsNodes() }.getOrDefault(emptyList())
                val lastRoot = nodes.lastOrNull()?.root
                val able = nodes.withIndex().filter { (_, n) -> n.boundsInRoot.let { it.width > 1 && it.height > 1 } && (n.root === lastRoot || r.nextInt(6) == 0) }
                val (i, n) = able.ifEmpty { return null }.random(r)
                return all[i] to n.says()
            }
            fun start() = ActivityScenario.launch<MainActivity>(Intent(ctx, MainActivity::class.java))
            var main = start(); var player: ActivityScenario<PlayerActivity>? = null; var playerSteps = 0
            Thread.setDefaultUncaughtExceptionHandler { _, e -> thrown += e }
            try {
                step(1_500)
                repeat(steps) { n ->
                    val what = r.nextInt(100)
                    fun note(s: String) { did += s; while (did.size > 25) did.removeFirst(); been[s.take(40)] = (been[s.take(40)] ?: 0) + 1 }
                    try {
                        when {
                            what < 58 -> pick(hasClickAction())?.let { (n2, s) -> note("tap $s"); n2.performClick() }
                            what < 64 -> pick(SemanticsMatcher("can be held") { SemanticsActions.OnLongClick in it.config && SemanticsActions.SetText !in it.config })?.let { (n2, s) -> note("hold $s"); n2.performTouchInput { longClick() } }
                            what < 82 -> pick(hasScrollAction())?.let { (n2, _) -> val d = r.nextInt(6); note("swipe $d"); n2.performTouchInput { when (d) { 0, 1, 2 -> swipeUp(); 3 -> swipeDown(); 4 -> swipeLeft(); else -> swipeRight() } } }
                            what < 88 -> pick(hasSetTextAction())?.let { (n2, s) -> val t = listOf("odd", "the film s01e02", "https://www.imdb.com/title/tt1000001/", "magnet:?xt=urn:btih:" + "a".repeat(40), "🎬", "a", "12", "me@example.org", "http://127.0.0.1:9/manifest.json").random(r); note("type $t in $s"); n2.performTextInput(t); if (r.nextBoolean()) n2.performImeAction() }
                            what < 98 -> { note("back"); if (player != null) player!!.onActivity { it.onBackPressedDispatcher.onBackPressed() } else main.onActivity { if (!it.isFinishing) it.onBackPressedDispatcher.onBackPressed() } }
                            else -> { note("turned"); if (player == null) main.recreate() else player!!.recreate() }
                        }
                    } catch (e: AssertionError) { /* out of sight, or gone meanwhile */ } catch (e: IllegalStateException) { if (e.stackTrace.none { "androidx.compose.ui.test" in it.className && "performTouch" in it.methodName } || "kinostash" in e.stackTrace.first().className) { if (e.message?.contains("no longer", true) != true) throw e } }
                    step(listOf(16L, 100L, 300L, 700L, 1_500L)[r.nextInt(5)]); if (n % 5 == 0) Thread.sleep(30)
                    thrown.firstOrNull()?.let { throw it }
                    var gone = false; runCatching { main.onActivity { gone = it.isFinishing } }.onFailure { gone = true }
                    if (gone) { note("(left the app, opened again)"); runCatching { main.close() }; main = start(); step(1_500); return@repeat }
                    if (player == null) shadowOf(ctx).nextStartedActivity?.let { i -> if (i.component?.className?.endsWith("PlayerActivity") == true) { note("PLAYER"); player = ActivityScenario.launch(i); playerSteps = 40 } else note("opens ${i.action} ${i.dataString?.take(40)}") }
                    else if (--playerSteps < 0 || runCatching { var f = false; player!!.onActivity { f = it.isFinishing }; f }.getOrDefault(true)) { note("PLAYER CLOSED"); runCatching { player!!.close() }; player = null; while (shadowOf(ctx).nextStartedActivity != null) Unit }
                }
            } finally { runCatching { player?.close() }; runCatching { main.close() } }
        }
    }

    @Test fun monkey() {
        org.junit.Assume.assumeTrue(System.getenv("KS_MONKEY") != null)
        // Nothing of this goes out into the world (groups, sign-ins).
        for (p in listOf("http", "https")) { System.setProperty("$p.proxyHost", "127.0.0.1"); System.setProperty("$p.proxyPort", "1") }
        System.setProperty("http.nonProxyHosts", "127.0.0.1|localhost")
        val from = System.getenv("KS_MONKEY")!!.toInt(); val began = System.currentTimeMillis()
        for (seed in from until from + 60) {
            if (System.currentTimeMillis() - began > (System.getenv("KS_MONKEY_MS")?.toLong() ?: 240_000L)) break
            did.clear()
            try { round(seed, 200); println("MONKEY seed $seed ok, ${been.size} different things") } catch (e: Throwable) {
                println("MONKEY seed $seed FAILED after ${did.joinToString("\n    ")}\n$e\n" + e.stackTrace.filter { "kinostash" in it.className || "androidx.compose.foundation" in it.className }.take(14).joinToString("\n    ") + "\nCAUSE " + e.cause + e.cause?.stackTrace?.filter { "kinostash" in it.className }?.take(8))
                throw e
            }
        }
        println("MONKEY did " + been.entries.sortedByDescending { it.value }.take(150).joinToString { "${it.key}×${it.value}" })
    }
}
