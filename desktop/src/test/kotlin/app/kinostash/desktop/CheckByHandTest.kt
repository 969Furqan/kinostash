package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadStatusText
import app.kinostash.android.downloads.Mend
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.DownloadsScreen
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.ProblemView
import app.kinostash.desktop.ui.DownloadsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Checking a finished download for damage from the lists on the phone and on Windows, and what they say about it. */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class CheckByHandTest {
    @get:Rule val rule = createComposeRule()
    private val played = ArrayList<String>()

    @Before fun setUp() {
        Core.init(TestPlatform("by-hand-ui")); OfflineDownloads.init(); OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) }
        Core.player = object : PlayerLauncher { override fun play(req: PlayRequest) {}; override fun playDownload(d: DownloadItem) { played += d.id } }
        for (n in 1..3) {
            val f = File(OfflineDownloads.itemDir("e$n"), "E$n.mkv").apply { parentFile.mkdirs(); writeText("x") }; val hash = "ab".repeat(20).takeIf { n < 3 }
            OfflineDownloads.store.add(DownloadItem("e$n", "Show · S1E$n · Part $n", "1080p", null, "series", "tt5", "tt5:1:$n", if (hash != null) "http://127.0.0.1:11470/$hash/$n" else "https://a.host/$n.mkv", hash, n, f.name, status = DownloadStatus.COMPLETED, bytesTotal = 1L shl 30, filePath = f.path, addedAt = n.toLong(), showName = "Show", season = 1, episode = n, episodeTitle = "Part $n"))
        }
    }
    private fun e(n: Int) = OfflineDownloads.store.get("e$n")!!
    private fun show(width: Int, page: @Composable () -> Unit) = rule.setContent { KinostashTheme { Box(Modifier.requiredSize(width.dp, 900.dp)) { page() } } }
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun set(n: Int, how: (DownloadItem) -> DownloadItem) { OfflineDownloads.store.update("e$n", block = how); rule.waitForIdle() }

    /** What's the same on both: the menu beside each, one episode or all of them, and changing your mind. */
    private fun fromTheMenu() {
        val more = rule.onAllNodesWithContentDescription("More"); assertEquals(3, more.fetchSemanticsNodes().size)
        more[1].performClick(); rule.onNodeWithText("Check for damage").performClick(); rule.waitForIdle()
        assertEquals(listOf(false, true, false), (1..3).map { e(it).repair }); assertTrue(played.isEmpty())
        set(2) { it.copy(mending = Mend(true, 34, 0, 130)) }; assertTrue(sees("Checking")); assertTrue(sees("2 min left · 34%")); assertTrue(!sees("damaged"))
        set(2) { it.copy(mending = Mend(false, 45, 12, 200, 3L shl 20)) }; assertTrue(sees("Repairing")); assertTrue(sees("3 min left · 45% · 12 damaged parts to go · 3.0 MB/s"))
        more[1].performClick(); rule.onNodeWithText("Stop repairing").performClick(); rule.waitForIdle()
        assertEquals(12, e(2).damaged); assertTrue(!e(2).repair && e(2).mending == null); assertTrue(sees("12 parts of it are damaged")); assertTrue(!sees("min left"))
        // One from a link: it says why not.
        more[2].performClick(); rule.onNodeWithText("Check for damage", substring = true).assertIsNotEnabled(); assertTrue(sees("It came from a link"))
        rule.onNodeWithText("Check all 2 episodes").performClick(); rule.waitForIdle(); assertEquals(listOf(true, true, false), (1..3).map { e(it).repair })
        for (n in 1..2) set(n) { it.copy(repair = false, damaged = -1, checkedAt = System.currentTimeMillis(), mended = if (n == 1) 0 else 12) }
        assertTrue(sees("No damage found")); assertTrue(sees("12 damaged parts repaired")); assertTrue(played.isEmpty())
    }

    @Test fun onThePhone() {
        show(400) { DownloadsScreen() }; assertTrue(sees("3 ready to watch offline")); rule.onNodeWithText("Show").performClick(); rule.waitForIdle(); fromTheMenu()
        // A long press opens it as well, a tap plays.
        rule.onNodeWithText("E1 · Part 1").performTouchInput { longClick() }; rule.waitForIdle(); assertTrue(sees("Check all 2 episodes")); rule.onNodeWithText("Check for damage").performTouchInput { click() }; rule.waitForIdle()
        assertEquals("$played", listOf(true, false), (1..2).map { e(it).repair }); assertEquals(emptyList<String>(), played); rule.onNodeWithText("E2 · Part 2").performClick(); assertEquals(listOf("e2"), played)
    }

    /** The line at the top, and the title's own: which it's at, and how long that takes. */
    @Test fun atTheTopOfThePhonesList() {
        show(400) { DownloadsScreen() }; for (n in 1..2) set(n) { it.copy(repair = true) }; set(1) { it.copy(mending = Mend(false, 45, 12, 200)) }
        assertTrue(sees("Repairing Show S1E1 · 3 min left · 1 more after it")); assertTrue(sees("3 episodes · 3 ready · repairing 45%"))
    }

    @Test fun onWindows() {
        show(1200) { DownloadsPage() }; fromTheMenu()
        // A right click opens it as well.
        rule.onNodeWithText("S1E1 · Part 1").performMouseInput { rightClick() }; rule.waitForIdle(); assertTrue(sees("Check all 2 episodes")); rule.onNodeWithText("Check for damage").performClick(); rule.waitForIdle(); assertTrue(e(1).repair); assertTrue(played.isEmpty())
        set(1) { it.copy(mending = Mend(true, 34, 0, 130)) }; assertTrue(sees("Checking Show S1E1 · 2 min left")); assertTrue(sees("checking 34%"))
    }

    /** It plays on while it's repaired: a line under its title says how long that takes. */
    @Test fun whileItPlays() {
        val on = androidx.compose.runtime.mutableStateOf<String?>("e1"); show(800) { app.kinostash.android.ui.RepairLine(on.value) }; assertTrue(!sees("this download"))
        set(1) { it.copy(repair = true, mending = Mend(true, 34, 0, null)) }; assertTrue(sees("Checking this download · 34%"))
        set(1) { it.copy(mending = Mend(false, 45, 12, 200, 1L shl 20)) }; assertTrue(sees("Repairing this download · 3 min left"))
        set(1) { it.copy(mending = Mend(false, 45, 12, null, 0, waits = true)) }; assertTrue(sees("Repairing this download · nobody is sending right now"))
        set(1) { it.copy(mending = null, error = "Will be repaired once you're on Wi‑Fi") }; assertTrue(sees("Will be repaired once you're on Wi‑Fi"))
        on.value = "e2"; rule.waitForIdle(); assertTrue(!sees("Will be")); on.value = "e1"; set(1) { it.copy(repair = false, error = null) }; assertTrue(!sees("this download"))
    }

    /** The player waits for it: how far it is, and how long it still takes. */
    @Test fun inThePlayer() {
        val p = OfflineDownloads.repairFirst("e1", 0, "PARSING")!!; assertEquals("e1", p.repairs); show(800) { ProblemView(p, onFix = {}) }
        assertTrue(sees("This download is damaged")); set(1) { it.copy(error = "Will be repaired once you're on Wi‑Fi") }; assertTrue(sees("Will be repaired once you're on Wi‑Fi"))
        set(1) { it.copy(error = null, mending = Mend.ASKING) }; assertTrue(sees("Checking: looking for someone who shares it"))
        set(1) { it.copy(mending = Mend(false, 70, 3, 59, 1L shl 20)) }; assertTrue(sees("Repairing: under a minute left · 70% · 3 damaged parts to go"))
        set(1) { it.copy(mending = Mend(false, 70, 3, null, 0, waits = true)) }; assertTrue(sees("Repairing: nobody is sending right now · 70%"))
        set(1) { it.copy(repair = false, mending = null) }; assertTrue(!sees("Repairing:")); assertNull(DownloadStatusText.repairs(OfflineDownloads.store.items.value))
    }
}
