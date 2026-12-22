package app.kinostash.desktop

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.AddonClient
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.StreamsNotice
import app.kinostash.desktop.ui.BoardPage
import app.kinostash.desktop.ui.DesktopNav
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Home on Windows without any addons, and how the first ones get there. */
class NoAddonsTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "movie/films", "series/shows")
    private val more = addons.streams("More")

    @Before fun setUp() {
        Core.init(TestPlatform("noaddons"))
        app.kinostash.android.downloads.OfflineDownloads.init()
        HomeTabs.current = ""
        addons.firstLaunch(cine, more)
    }
    @After fun tearDown() { addons.close() }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(15_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun names() = Core.addons.addons.value.map { it.name }
    private fun up() = listOf(cine, more).forEach { it.down = false; AddonClient.health.reset(it.url.removeSuffix("/manifest.json")) }

    @Test fun homeSaysWhatsMissing() {
        cine.down = true; more.down = true
        runBlocking { Core.addons.installFirst() }
        rule.setContent { KinostashTheme { BoardPage(DesktopNav()) } }
        until("why there's nothing") { there("Couldn't get the first addons") }
        up()
        rule.onNodeWithText("Try again").performClick()
        until("the addons") { names() == listOf("Cine", "More") && !there("Couldn't get the first addons") }
        rule.runOnIdle { Core.addons.addons.value.forEach(Core.addons::remove) }
        until("that there are none") { there("No addons") }
        rule.onNodeWithText("Install default addons").performClick()
        until("the addons") { names() == listOf("Cine", "More") && !there("No addons") }
    }

    @Test fun closedHalfwayTheRestComesNextTime() {
        more.manifestAfterMs = 2_000
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        val first = scope.launch { Core.addons.installFirst() }
        until("the first one") { names() == listOf("Cine") }
        first.cancel()
        runBlocking { first.join() }
        assertTrue(Core.addons.awaitsFirst && !Core.addons.installingFirst.value)
        runBlocking { Core.addons.installFirst() }
        assertEquals(listOf("Cine", "More"), names())
        assertTrue(!Core.addons.awaitsFirst)
        // Added again with other settings, it keeps its place.
        val again = addons.catalogs("Cine II", "movie/films").apply { manifest.put("id", "test.Cine") }
        runBlocking { Core.addons.install(again.url) }
        assertEquals(listOf("Cine II", "More"), names())
        assertEquals("Cine", runBlocking { Core.addons.preview(cine.url) }.name)
        assertEquals("only looked at", listOf("Cine II", "More"), names())
    }

    @Test fun theWords() {
        assertEquals("You're offline", StreamsNotice.noAddons(waiting = true, online = false).first)
        assertEquals("Couldn't get the first addons", StreamsNotice.noAddons(waiting = true, online = true).first)
        assertEquals("No addons", StreamsNotice.noAddons(waiting = false, online = false).first)
        assertEquals("Nothing to browse yet", StreamsNotice.noAddons(waiting = false, online = true, some = true).first)
    }
}
