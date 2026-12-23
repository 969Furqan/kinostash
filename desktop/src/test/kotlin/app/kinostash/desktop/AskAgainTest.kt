package app.kinostash.desktop

import androidx.compose.ui.test.junit4.createComposeRule
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.AddonHttp
import app.kinostash.android.ui.Copies
import app.kinostash.android.ui.StreamsNotice
import app.kinostash.android.ui.rememberCopies
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** An addon that doesn't answer is asked again by itself while its streams are being looked at, and only that one. */
class AskAgainTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    private val quick = addons.streams("Quick")
    private val slow = addons.streams("Slow")
    private lateinit var copies: Copies

    @Before fun setUp() { Core.init(TestPlatform("again")) }
    @After fun tearDown() = addons.close()

    private fun open(id: String) { addons.install(); rule.setContent { copies = rememberCopies("movie", id) } }
    private fun names() = copies.list.map { it.name }
    private fun times(a: FakeAddons.FakeAddon) = a.asked.count { it.startsWith("/stream/") }

    @Test fun itsStreamsJoinTheListWhenTheyCome() {
        quick.has("movie", "tt9001", "Quick 480p" to 9)
        slow.has("movie", "tt9001", "Slow 1080p" to 500)
        slow.stumbles.set(2 * AddonHttp.MAX_ATTEMPTS) // the first time, and once more
        open("tt9001")
        rule.until("what there is, and who's still asked") { !copies.loading && names() == listOf("Quick 480p") && copies.asking && copies.failed == listOf("Slow") }
        rule.until("the rest") { names() == listOf("Slow 1080p", "Quick 480p") }
        assertTrue(copies.failed.isEmpty())
        rule.until("that it stops asking") { !copies.asking }
        assertEquals("only the one that didn't answer is asked again", 1, times(quick))
        // Whoever looks next (Play, the player) has them too, without asking anyone.
        val asked = times(slow)
        assertEquals(2, runBlocking { Core.addons.streamsFlow("movie", "tt9001").last() }.items.size)
        assertEquals(asked, times(slow))
    }

    @Test fun afterAWhileItGivesUpUntilYouSaySo() {
        quick.has("movie", "tt9002", "Quick 480p" to 9)
        slow.down = true
        open("tt9002")
        rule.until("that it gives up") { !copies.loading && copies.failed == listOf("Slow") && !copies.asking && times(slow) > AddonHttp.MAX_ATTEMPTS }
        slow.down = false
        slow.has("movie", "tt9002", "Slow 1080p" to 500)
        rule.runOnIdle { copies.again() }
        rule.until("the rest") { names().size == 2 && copies.failed.isEmpty() && !copies.loading }
        assertEquals(1, times(quick))
    }

    @Test fun whatItSays() {
        assertEquals("Slow hasn't answered yet. Kinostash keeps asking, so more streams may come in.", StreamsNotice.missing(listOf("Slow"), asking = true))
        assertEquals("Slow didn't answer, so some streams may be missing.", StreamsNotice.missing(listOf("Slow")))
        assertEquals("Waiting for Slow", StreamsNotice.empty(listOf("Slow"), asking = true).first)
        assertEquals("No streams found", StreamsNotice.empty(emptyList(), asking = true).first)
        assertFalse("yet" in StreamsNotice.empty(listOf("Slow")).second)
    }
}
