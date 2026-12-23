package app.kinostash.android

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.Connectivity
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlayerLauncher
import app.kinostash.android.ui.FirstRun
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.ui.Incoming
import app.kinostash.android.ui.LinkActivity
import app.kinostash.android.ui.MainActivity
import app.kinostash.android.ui.ProfileGate
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What other apps send: links and messages shared with Kinostash, selected words, Stremio links. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SharedLinkTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = appScreens()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "movie/films", "series/shows")
    private var scenario: ActivityScenario<MainActivity>? = null

    @Suppress("UNCHECKED_CAST")
    @Before fun setUp() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).run { addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        (Connectivity::class.java.getDeclaredField("_online").apply { isAccessible = true }.get(Connectivity) as MutableStateFlow<Boolean>).value = true
        FirstRun.done()
        HomeTabs.current = ""
        Core.searches.clear()
        Incoming.done()
        ProfileGate.show = false
        addons.install()
        AddonClient.health.reset(cine.url.removeSuffix("/manifest.json"))
    }
    @After fun tearDown() { scenario?.close(); addons.close(); Incoming.done(); ProfileGate.show = false }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(20_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what (showing: ${rule.shown()})", e) }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun onTab(name: String) = rule.onAllNodes(hasText(name) and isSelected()).fetchSemanticsNodes().isNotEmpty()
    private fun start(intent: Intent) { scenario = ActivityScenario.launch(through(intent)) }
    /** To the app as it is, already open. */
    private fun send(intent: Intent) = through(intent).let { i -> scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, i) } }
    private fun through(intent: Intent) = if (intent.component == null) sentOn(intent) else intent
    private fun back() = scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun share(text: String, subject: String? = null) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, subject)
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle(); Thread.sleep(30) } }

    @Test fun aSharedLinkOpensItsTitleOnce() {
        cine.film("tt0116282", "Fargo", "1996")
        start(share("Fargo (1996) ⭐ 8.1 | Crime, Thriller\nhttps://www.imdb.com/title/tt0116282/"))
        until("its page") { there("Add to library") && there("Fargo") }
        back()
        until("Home") { !there("Add to library") && onTab("Home") }
        // Turning the phone, or coming back to the app later, doesn't open it again.
        scenario!!.recreate()
        settle(1_500)
        assertTrue(!there("Add to library"))
        // Another one, with the app open.
        cine.details("series", "tt2802850", "Fargo, the series", videos = listOf(FakeAddons.episode("tt2802850", 1, 1), FakeAddons.episode("tt2802850", 1, 2)))
        send(share("https://www.imdb.com/title/tt2802850/"))
        until("the other page") { there("Fargo, the series") }
        // The same again: Back still leaves it with one press.
        send(share("https://www.imdb.com/title/tt2802850/"))
        until("that it's done") { Incoming.item == null }
        back()
        until("Home") { !there("Fargo, the series") && onTab("Home") }
    }

    @Test fun selectedWordsAreSearchedFor() {
        cine.finds("movie/films", "Past Lives", Triple("tt13238346", "Past Lives", "2023"))
        HomeTabs.current = "series"
        start(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "Past Lives"))
        until("the results") { there("2023 · Movie") }
        rule.onNode(hasSetTextAction() and hasText("Past Lives")).assertExists()
        // With something else searched for since, on another tab.
        cine.finds("movie/films", "Ronin", Triple("tt0122690", "Ronin", "1998"))
        rule.onAllNodesWithText("Library").onLast().performClick()
        until("the library") { onTab("Library") }
        send(share("Seen “Ronin” on Netflix yet?"))
        until("the results") { there("1998 · Movie") && !there("2023 · Movie") }
    }

    @Test fun aStremioLinkOpensTheEpisode() {
        cine.details("series", "tt2802850", "Fargo", videos = listOf(FakeAddons.episode("tt2802850", 1, 1), FakeAddons.episode("tt2802850", 1, 2)))
        addons.streams("Quick").has("series", "tt2802850:1:2", "Quick 720p" to 5)
        addons.install()
        start(Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/series/tt2802850/tt2802850:1:2")))
        until("the episode's streams") { there("Quick 720p") }
        back()
        until("the series' page") { there("Add to library") && !there("Quick 720p") }
        back()
        until("Home") { onTab("Home") }
    }

    private val hash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c"
    private fun magnet(name: String?, h: String = hash) = "magnet:?xt=urn:btih:$h" + (name?.let { "&dn=" + Uri.encode(it) } ?: "")

    /** With a streaming server that knows some torrents, and a player that only notes what it's to play. */
    private fun withTorrents(block: (FakeServer, List<PlayRequest>) -> Unit) {
        val before = Core.server to Core.player
        val server = FakeServer(); val played = ArrayList<PlayRequest>()
        Core.server = server
        Core.player = object : PlayerLauncher { override fun play(req: PlayRequest) { played += req }; override fun playDownload(d: DownloadItem) {} }
        try { block(server, played) } finally { Core.server = before.first; Core.player = before.second }
    }

    @Test fun aMagnetIsACopyOfItsFilm() = withTorrents { _, played ->
        cine.finds("movie/films", "Dune Part Two", Triple("tt7720001", "Dune: Part Two", "2024"))
        cine.film("tt7720001", "Dune: Part Two", "2024")
        addons.streams("Quick").has("movie", "tt7720001", "Quick 2160p" to 500); addons.install()
        start(Intent(Intent.ACTION_VIEW, Uri.parse(magnet("Dune.Part.Two.2024.720p.WEB-DL.mkv"))))
        until("its page") { there("Add to library") && there("Dune: Part Two") }
        rule.onNodeWithText("Play").performClick()
        until("playing") { played.isNotEmpty() }
        assertEquals(hash to "tt7720001", played.single().stream!!.infoHash to played.single().videoId)
        // In the list it's on top, and it can go again.
        rule.onNodeWithText("Choose stream").performClick()
        until("the streams") { there("Your link") && there("Quick 2160p") }
        rule.onAllNodesWithText("Your link", substring = true).onFirst().performTouchInput { longClick() }
        until("its menu") { there("Copy magnet link") }
        rule.onNodeWithText("Forget this link").performClick()
        until("that it's gone") { !there("Your link") && there("Quick 2160p") }
    }

    @Test fun aMagnetForAnEpisodeOpensThere() = withTorrents { _, _ ->
        cine.finds("series/shows", "Severance", Triple("tt7720002", "Severance", "2022-"))
        cine.details("series", "tt7720002", "Severance", videos = listOf(FakeAddons.episode("tt7720002", 2, 2), FakeAddons.episode("tt7720002", 2, 3)))
        start(share("New one's out!\n" + magnet("Severance.S02E03.1080p.WEB.h264")))
        until("the episode's streams") { there("Your link") }
        back()
        until("the series' page") { there("Add to library") && !there("Your link") }
        // Pasted into the search box: its card goes there too.
        back()
        until("Home") { onTab("Home") && !there("Add to library") }
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(magnet("Severance.S02E02.1080p.WEB.h264", "a".repeat(40)))
        until("its card") { rule.onAllNodesWithText("Severance").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText("Severance", substring = false).onFirst().performClick()
        until("the episode's streams") { there("Your link") }
    }

    @Test fun aTorrentThatDoesntSayWhatItIs() = withTorrents { server, _ ->
        start(share(magnet(null)))
        until("the message") { there("Nobody who has it answered") }
        server.has(hash, "Calculus.Course", "Calculus/Lecture 1 Limits.mp4", "Calculus/Lecture 2 Continuity.mp4")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        server.gate = gate
        rule.onNodeWithText("Try again").performClick()
        until("why it takes a while") { there("Asking others who have this torrent") }
        gate.complete(Unit)
        until("a page of its own") { there("Calculus Course") && there("Lecture 1 Limits") && there("Lecture 2 Continuity") }
        assertTrue("no title of that name: nothing about playing a copy", there("From a link you opened"))
    }

    private fun names() = Core.addons.addons.value.map { it.name }

    @Test fun anAddonsLinkAsksFirst() {
        // Any web page can open one of these.
        val other = addons.catalogs("Other", "movie/more")
        start(Intent(Intent.ACTION_VIEW, Uri.parse(other.url.replace("http://", "stremio://"))))
        settle(1_500)
        assertEquals("nothing is added by itself", listOf("Cine"), names())
        // (That one couldn't be reached: it's asked for over https, which the test's server doesn't do.)
        until("that it can't be had") { there("Couldn't load that addon") && there("Try again") }
        rule.onNodeWithText("Close").performClick()
        send(share(other.url))
        until("the question") { there("Add Other?") && there("From localhost") && there("Catalogs · Info") }
        rule.onNodeWithText("Cancel").performClick()
        until("that it's gone") { Incoming.item == null && !there("Add Other?") }
        assertEquals(listOf("Cine"), names())
        send(share("This one's good: ${other.url}"))
        until("the question") { there("Add Other?") }
        rule.onNodeWithText("Add").performClick()
        until("the addon") { names() == listOf("Cine", "Other") && !there("Add Other?") }
        assertNull(Incoming.item)
        // There already: nothing to ask.
        send(share(other.url))
        until("that it's done") { Incoming.item == null }
        settle(500)
        assertTrue(!there("Add Other?") && !there("Replace Other?"))
        // The same addon with other settings goes where the old one was.
        val again = addons.catalogs("Cine II", "movie/films").apply { manifest.put("id", "test.Cine") }
        send(share(again.url))
        until("the question") { there("Replace Cine II?") && there("You have this addon") }
        rule.onNodeWithText("Replace").performClick()
        until("the new one") { names() == listOf("Cine II", "Other") }
    }

    /** "New episode": the show opens, without a look-up that an addon could keep waiting. */
    @Test fun aNotificationOpensItsShow() {
        cine.down = true
        start(shadowOf(MainActivity.pending(app, MainActivity.EXTRA_OPEN_TITLE, "series|tt2802899")).savedIntent)
        until("a title's page") { there("Try again") && !there("Couldn't look that up") }
        cine.down = false
        cine.details("series", "tt2802899", "Fargo again", videos = listOf(FakeAddons.episode("tt2802899", 1, 1)))
        AddonClient.health.reset(cine.url.removeSuffix("/manifest.json"))
        rule.onNodeWithText("Try again").performClick()
        until("the show") { there("Add to library") && there("Fargo again") }
    }

    /**
     * Tapping the app's icon goes back to where you were, a film included. (Which Android decides by this:
     * "singleTask" would close the film. The app is only ever opened a second time in its own window to go away again.)
     */
    @Test fun theIconBringsYouBack() {
        val main = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, main.launchMode)
        val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(app, MainActivity::class.java)
        assertTrue("the same to Android, however the app was opened first", icon.filterEquals(MainActivity.intent(app)))
        fun opened(i: Intent, inOurs: Boolean): Boolean = Robolectric.buildActivity(MainActivity::class.java, i).use { page ->
            shadowOf(page.get()).setIsTaskRoot(false)
            val task = Shadow.newInstanceOf(ActivityManager.AppTask::class.java)
            shadowOf(task).setTaskInfo(ActivityManager.RecentTaskInfo().apply { @Suppress("DEPRECATION") id = if (inOurs) page.get().taskId else 77_777 })
            shadowOf(app.getSystemService(ActivityManager::class.java)).setAppTasks(listOf(task))
            page.create()
            !page.get().isFinishing
        }
        assertTrue("on top of the film: closes again", !opened(Intent(icon), inOurs = true))
        assertTrue("sent there by a link or notification: stays", opened(MainActivity.intent(app), inOurs = true))
        assertTrue("in another app's window: stays", opened(Intent(icon), inOurs = false))
    }

    @Test fun nothingToOpenIsSaidSo() {
        start(share("Dinner at eight? I could bring something, or we go out, whatever you two would like best. Let me know by five please."))
        until("the message") { there("No title found in that") }
        rule.onNodeWithText("Search").performClick()
        until("an empty search box to type in") { rule.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        // Nobody answers: asked again with a tap.
        cine.film("tt0116287", "Heat", "1995"); cine.answer("/meta/series/tt0116287.json", "{}")
        cine.down = true
        send(share("https://www.imdb.com/title/tt0116287/"))
        until("the message") { there("Couldn't look that up") }
        cine.down = false
        AddonClient.health.reset(cine.url.removeSuffix("/manifest.json"))
        rule.onNodeWithText("Try again").performClick()
        until("its page") { there("Add to library") && there("Heat") }
    }

    @Test fun whosWatchingComesFirst() {
        cine.film("tt0116288", "Brazil", "1985")
        ProfileGate.show = true
        start(share("https://www.imdb.com/title/tt0116288/"))
        until("the question") { there("Who's watching?") }
        settle(1_000)
        assertTrue("it didn't wait", !there("Add to library"))
        // Someone else restarts the app: it's kept for them.
        Incoming.keepForRestart()
        Incoming.done()
        Incoming.restore()
        assertEquals("https://www.imdb.com/title/tt0116288/", Incoming.item?.text)
        ProfileGate.show = false
        until("its page") { there("Add to library") && there("Brazil") }
        Incoming.restore()
        assertNull("only once", Incoming.item)
    }

    @Test fun turningThePhoneKeepsThePageYouWentTo() {
        start(MainActivity.intent(app).putExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, true)) // the notification of a download
        until("Downloads") { onTab("Downloads") }
        rule.onAllNodesWithText("Library").onLast().performClick()
        until("the library") { onTab("Library") }
        scenario!!.recreate()
        settle(800)
        assertTrue(onTab("Library"))
    }

    @Test fun otherAppsFindIt() {
        fun offered(i: Intent) = app.packageManager.queryIntentActivities(i, 0).filter { it.activityInfo.packageName == app.packageName }
        assertEquals(LinkActivity::class.java.name, offered(Intent(Intent.ACTION_SEND).setType("text/plain")).single().activityInfo.name)
        assertEquals(1, offered(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")).size)
        assertEquals(1, offered(Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/movie/tt0116282")).addCategory(Intent.CATEGORY_BROWSABLE)).size)
        assertEquals(1, offered(Intent(Intent.ACTION_VIEW, Uri.parse(magnet("x"))).addCategory(Intent.CATEGORY_BROWSABLE)).size)
        assertEquals(0, offered(Intent(Intent.ACTION_SEND).setType("image/jpeg")).size)
        // Sharing from Kinostash doesn't offer Kinostash.
        Core.platform.shareText("Share", "Fargo (1996)")
        val chooser = shadowOf(app).nextStartedActivity
        @Suppress("DEPRECATION")
        assertEquals(listOf(ComponentName(app, LinkActivity::class.java)), chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList())
        // Nor does opening a copy in another app.
        Core.platform.openUrl(magnet("x")); shadowOf(android.os.Looper.getMainLooper()).idle()
        val other = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, other.action)
        @Suppress("DEPRECATION")
        assertEquals(listOf(ComponentName(app, LinkActivity::class.java)), other.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList())
    }
}
