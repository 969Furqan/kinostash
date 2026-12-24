package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import app.kinostash.android.Core
import app.kinostash.android.ui.BackDispatcher
import app.kinostash.android.OddAddon
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.desktop.ui.DesktopRoot
import org.junit.Test
import kotlin.random.Random

/**
 * Random clicks, wheel turns and typing, with an addon that sends odd things ([OddAddon]): nothing may crash. Only when asked:
 * KS_MONKEY=<first seed> ./gradlew :desktop:test --tests '*MonkeyTest*' (KS_MONKEY_MS: for how long, four minutes otherwise).
 */
@OptIn(ExperimentalTestApi::class)
class MonkeyTest {
    private val did = ArrayDeque<String>()
    private val been = java.util.TreeMap<String, Int>()
    private val thrown = java.util.Collections.synchronizedList(ArrayList<Throwable>())
    private fun SemanticsNode.says() = ((config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: "") + (config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: "")).replace('\n', ' ').take(45)
    private fun note(s: String) {  did += s; while (did.size > 25) did.removeFirst(); been[s.take(40)] = (been[s.take(40)] ?: 0) + 1 }

    private fun round(seed: Int, steps: Int) = OddAddon(seed).use { odd ->
        val r = Random(seed)
        Core.device.prefs("addon_repo").edit().putBoolean("bundled_torrentsdb", true).commit()
        Core.addons.addons.value.toList().forEach(Core.addons::remove)
        kotlinx.coroutines.runBlocking { Core.addons.install(odd.url) }
        odd.calm = seed % 2 == 0
        runDesktopComposeUiTest(listOf(1280, 900, 720, 1900)[seed % 4], listOf(820, 620, 520, 1000)[seed % 4]) {
            mainClock.autoAdvance = false
            setContent { KinostashTheme { Box(Modifier.fillMaxSize()) { DesktopRoot() } } }
            fun step(ms: Long) { mainClock.advanceTimeBy(ms); waitForIdle() }
            fun pick(m: SemanticsMatcher): Pair<SemanticsNodeInteraction, String>? {
                val all = onAllNodes(m); val nodes = runCatching { all.fetchSemanticsNodes() }.getOrDefault(emptyList())
                val lastRoot = nodes.lastOrNull()?.root
                val able = nodes.withIndex().filter { (_, n) -> n.boundsInRoot.let { it.width > 1 && it.height > 1 } && (n.root === lastRoot || r.nextInt(6) == 0) }
                val (i, n) = able.ifEmpty { return null }.random(r)
                return all[i] to n.says()
            }
            step(1_000)
            repeat(steps) { n ->
                val what = r.nextInt(100)
                try {
                    when {
                        what < 62 -> pick(hasClickAction())?.let { (n2, s) -> note("click $s"); n2.performClick() }
                        what < 67 -> pick(hasClickAction())?.let { (n2, s) -> note("right $s"); n2.performMouseInput { rightClick() } }
                        what < 82 -> pick(hasScrollAction())?.let { (n2, _) -> val d = r.nextInt(-3, 12); note("wheel $d"); n2.performMouseInput { scroll(d * 1f) } }
                        what < 89 -> pick(hasSetTextAction())?.let { (n2, s) -> val t = listOf("odd", "the film s01e02", "https://www.imdb.com/title/tt1000001/", "magnet:?xt=urn:btih:" + "a".repeat(40), "🎬", "a", "12", "me@example.org", "http://127.0.0.1:9/manifest.json").random(r); note("type $t in $s"); n2.performTextInput(t); if (r.nextBoolean()) runCatching { n2.performImeAction() } }
                        what < 97 -> { note("escape"); runOnUiThread { BackDispatcher.back() } }
                        else -> { val i = r.nextInt(8); note("ctrl $i"); runOnUiThread { app.kinostash.desktop.ui.DesktopShortcuts.goTo(i) } }
                    }
                } catch (e: AssertionError) { } catch (e: java.awt.HeadlessException) { } catch (e: IllegalStateException) { if ("outside the Compose root" !in e.message.orEmpty()) throw e }
                step(listOf(16L, 100L, 300L, 700L, 1_500L)[r.nextInt(5)]); if (n % 5 == 0) Thread.sleep(30)
                thrown.firstOrNull()?.let { throw it }
            }
        }
    }

    @Test fun monkey() {
        org.junit.Assume.assumeTrue(System.getenv("KS_MONKEY") != null)
        app.kinostash.desktop.ui.InThePauses.use() // (as the app does)
        // Nothing of this goes out into the world (groups, sign-ins).
        for (p in listOf("http", "https")) { System.setProperty("$p.proxyHost", "127.0.0.1"); System.setProperty("$p.proxyPort", "1") }
        System.setProperty("http.nonProxyHosts", "127.0.0.1|localhost")
        Core.init(TestPlatform("monkey")); OfflineDownloads.init()
        Core.server = app.kinostash.android.FakeServer(); Core.updates = DesktopUpdates()
        Core.player = object : app.kinostash.android.player.PlayerLauncher {
            override fun play(req: PlayRequest) { note("PLAYER ${req.title.take(20)}") }
            override fun playDownload(d: app.kinostash.android.downloads.DownloadItem) { note("PLAYER download") }
        }
        app.kinostash.android.data.Connectivity.ask = { true }
        Thread.setDefaultUncaughtExceptionHandler { _, e -> thrown += e }
        val from = System.getenv("KS_MONKEY")!!.toInt(); val began = System.currentTimeMillis()
        for (seed in from until from + 80) {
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
