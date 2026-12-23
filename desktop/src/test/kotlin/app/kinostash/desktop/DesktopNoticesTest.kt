package app.kinostash.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.kinostash.android.Core
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.Notice
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.NotificationsBlocked
import app.kinostash.desktop.ui.DesktopNav
import app.kinostash.desktop.ui.DesktopShortcuts
import app.kinostash.desktop.ui.Page
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import javax.swing.SwingUtilities

/** Windows' own notifications: only when you're not looking at Kinostash, and a click leads to what they're about. */
class DesktopNoticesTest {
    @get:Rule val rule = createComposeRule()

    private class Bar : DesktopNotices.Taskbar {
        val shown = mutableListOf<Notice>()
        var click: (() -> Unit)? = null
        override fun show(n: Notice, onClick: () -> Unit) { shown += n; click = onClick }
        override fun clear() { click = null }
        val last get() = shown.last().run { title to text }
    }

    private val bar = Bar()
    private val asWindowsDoes = DesktopNotices.taskbar
    private val really = DesktopNotices.looking
    private val said = mutableListOf<String>()
    private var may = true
    private var askedFor = 0

    @Before fun setUp() {
        Core.init(object : TestPlatform("notices") {
            override fun toast(message: String, long: Boolean) { said += message }
            override fun mayNotify() = may
            override fun allowNotifications() { askedFor++; may = true }
        })
        OfflineDownloads.init()
        DesktopNotices.taskbar = bar; DesktopNotices.looking = { false }; DesktopShortcuts.nav = DesktopNav()
    }
    @After fun tearDown() { onScreen { DesktopNotices.seen() }; DesktopNotices.taskbar = asWindowsDoes; DesktopNotices.looking = really; DesktopShortcuts.nav = null }

    private fun onScreen(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
    private fun done(episode: Int) {
        DesktopNotices.downloaded(DownloadItem("d$episode", "Show · S1E$episode", "", null, "series", "tt5201", "tt5201:1:$episode", "http://x/$episode", null, null, null, showName = "Show", season = 1, episode = episode, episodeTitle = "Part $episode"))
        onScreen {}
    }

    @Test fun downloadsThatFinishedMeanwhile() {
        done(2); assertEquals("Ready to watch: Show" to "S1E2 Part 2", bar.last)
        done(1); assertEquals("Ready to watch: Show" to "2 episodes: S1E1, S1E2", bar.last)
        onScreen { bar.click!!() }; onScreen {}
        assertEquals(Page.Kind.DOWNLOADS, DesktopShortcuts.nav!!.current.kind)
        assertEquals("gone, now that you're back", null, bar.click)
        done(3); assertEquals("Ready to watch: Show" to "S1E3 Part 3", bar.last)
        // Looking at it: just a line at the bottom, as before.
        DesktopNotices.looking = { true }
        done(4); assertEquals(3, bar.shown.size); assertEquals(listOf("Downloaded: Show · S1E4"), said)
    }

    @Test fun aNewEpisode() {
        val new = Notice.newEpisodes(listOf(EpisodeRelease("tt5202", "Show", null, "tt5202:2:3", 2, 3, "Pilot", 0)))
        DesktopNotices.tell(new); onScreen {}
        assertEquals("New episode: Show" to "S2E3 Pilot", bar.last)
        onScreen { bar.click!!() }; onScreen {}
        DesktopShortcuts.nav!!.current.let { assertEquals(Page.Kind.DETAIL, it.kind); assertEquals("tt5202", it.id) }
        DesktopNotices.looking = { true }
        DesktopNotices.tell(new); onScreen {}
        assertEquals(1, bar.shown.size)
    }

    @Test fun manyEpisodes() = assertEquals("S1E1, S1E2, S1E3, S1E4, S1E5, S1E6 and 4 more", Notice.newEpisodes((1..10).map { EpisodeRelease("tt5203", "Show", null, "v$it", 1, it, "", 0) }).text)

    @Test fun theSettingSaysWhenTheyreBlocked() {
        may = false
        val window = object : WindowInfo { override var isWindowFocused by mutableStateOf(true) }
        rule.setContent { CompositionLocalProvider(LocalWindowInfo provides window) { KinostashTheme { NotificationsBlocked() } } }
        rule.onNodeWithText("Your phone doesn't let Kinostash show notifications.").assertExists()
        rule.onNodeWithText("Allow").performClick()
        assertEquals(1, askedFor)
        // The phone's own page came up, and now you're back from it.
        window.isWindowFocused = false; rule.waitForIdle(); window.isWindowFocused = true; rule.waitForIdle()
        rule.onNodeWithText("Allow").assertDoesNotExist()
    }
}
