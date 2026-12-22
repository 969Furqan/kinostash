package app.kinostash.android

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.Connectivity
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.ui.Incoming
import app.kinostash.android.ui.MainActivity
import app.kinostash.android.ui.ProfileGate
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The app opened for the first time, when its first addons can't be had, and when all addons are gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class FirstLaunchTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "movie/films", "series/shows")
    private val more = addons.streams("More")
    private var scenario: ActivityScenario<MainActivity>? = null

    @Suppress("UNCHECKED_CAST")
    private fun online(on: Boolean, noticed: Boolean = true) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (on) shadowOf(caps).run { addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        if (noticed) (Connectivity::class.java.getDeclaredField("_online").apply { isAccessible = true }.get(Connectivity) as MutableStateFlow<Boolean>).value = on
    }

    @Before fun setUp() { online(true); HomeTabs.current = ""; Incoming.done(); ProfileGate.show = false; addons.firstLaunch(cine, more) }
    @After fun tearDown() { scenario?.close(); addons.close() }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(20_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what (showing: ${rule.shown()})", e) }
    }
    private fun there(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun start(intent: Intent = Intent(Intent.ACTION_MAIN)) { scenario = ActivityScenario.launch(intent.setClass(app, MainActivity::class.java)) }
    private fun names() = Core.addons.addons.value.map { it.name }
    private fun up() = listOf(cine, more).forEach { it.down = false; AddonClient.health.reset(it.url.removeSuffix("/manifest.json")) }

    @Test fun homeSaysWhatsMissingAndTriesAgain() {
        cine.down = true; more.down = true
        start()
        until("why there's nothing") { there("Couldn't get the first addons") }
        up()
        rule.onNodeWithText("Try again").performClick()
        until("the addons") { names() == listOf("Cine", "More") && !there("Couldn't get the first addons") }
        // All removed: it doesn't bring them back by itself.
        Core.addons.addons.value.forEach(Core.addons::remove)
        until("that there are none") { there("No addons") }
        scenario!!.recreate()
        until("that there are none") { there("No addons") }
        assertTrue(names().isEmpty())
        rule.onNodeWithText("Install default addons").performClick()
        until("the addons") { names() == listOf("Cine", "More") && !there("No addons") }
        // Only ones without catalogs left: there's nothing to browse, and that isn't for the default ones to solve.
        Core.addons.remove(Core.addons.addons.value.first())
        until("that there's nothing to browse") { there("None of your addons has catalogs") }
        assertTrue(!there("Install default addons"))
    }

    @Test fun onlineAgainTheFirstAddonsCome() {
        online(false)
        cine.down = true; more.down = true
        start()
        until("that it's offline") { there("The first ones are installed by themselves once you're online") }
        assertTrue(!there("Try again"))
        up()
        online(true, noticed = false) // the app has to notice by itself
        until("the addons") { names() == listOf("Cine", "More") && !there("The first ones are installed by themselves") }
    }

    @Test fun aLinkOpenedFirstWaitsForThem() {
        cine.film("tt0116292", "Fargo", "1996"); cine.answer("/meta/series/tt0116292.json", "{}")
        val gate = java.util.concurrent.CountDownLatch(1) // (the page itself can take a while to come up in a test)
        cine.manifestGate = gate
        start(sentOn(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://www.imdb.com/title/tt0116292/")))
        until("that it's looked up") { there("Finding the title…") }
        gate.countDown()
        until("its page") { there("Add to library") && there("Fargo") }
        assertEquals("Cine", names().first())
    }
}
