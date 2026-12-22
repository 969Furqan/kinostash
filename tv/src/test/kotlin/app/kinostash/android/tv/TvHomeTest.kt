package app.kinostash.android.tv

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.kinostash.android.FakeAddons
import app.kinostash.android.Settled
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.KinostashTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The TV's Home with only the remote: the row you're in says what it is, and rows with nothing in them take no room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@OptIn(ExperimentalTestApi::class)
class TvHomeTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val addons = FakeAddons()

    @Before fun setUp() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        app.kinostash.android.data.Connectivity.ask = { true }
    }

    @After fun tearDown() { addons.close() }

    /** An addon with these rows for Home: a name, and how many films it has. */
    private fun rows(vararg rows: Pair<String, Int>) {
        val a = addons.addon("Rows", JSONObject().put("resources", JSONArray(listOf("catalog", "meta"))).put("catalogs", JSONArray(rows.map { (name, _) ->
            JSONObject().put("type", "movie").put("id", "home-$name").put("name", name)
        })).toString())
        rows.forEach { (name, n) ->
            val films = (1..n).map { JSONObject().put("id", "home$name$it").put("type", "movie").put("name", "$name film $it").put("releaseInfo", "2020") }
            a.answer("/catalog/movie/home-$name.json", JSONObject().put("metas", JSONArray(films)).toString(), afterMs = if (n == 0) 900 else 300)
            films.forEach { a.film(it.getString("id"), it.getString("name"), "2020") }
        }
        addons.install()
    }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(15_000) { runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    /** From where to where it is, if it is (also what the list cuts off of it). */
    private fun rowName(name: String): ClosedFloatingPointRange<Float>? =
        rule.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().firstOrNull { n -> n.config.toString().contains("$name · Movies") || n.config.toString().contains("[$name]") }
            ?.let { it.positionInRoot.y..it.positionInRoot.y + it.size.height }
    private fun card(name: String) = rule.onAllNodes(isFocused() and (hasText(name, substring = true) or hasContentDescription(name, substring = true)))
        .fetchSemanticsNodes().firstOrNull()?.boundsInRoot
    private fun px(d: Dp) = with(rule.density) { d.toPx() }

    /** The app's open: Play has the focus. */
    private fun open() {
        rule.setContent { KinostashTheme { TvHome(TvNav()) } }
        until("Play") { card("Play") != null }
    }
    /** Down (or up) to this row; everything has settled. */
    private fun go(way: Key, row: String) {
        press(way)
        until("a card of $row") { card("$row film") != null }
        rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
    }

    @Test fun theRowYoureInSaysWhatItIs() = down()

    /** With animations turned off, everything jumps to its place at once. */
    @Test fun alsoWithoutAnimations() {
        android.provider.Settings.Global.putFloat(rule.activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        down()
    }

    private fun down() {
        rows("Nothing" to 0, "Ones" to 12, "Twos" to 12, "Nothing again" to 0, "Threes" to 3, "Fours" to 12)
        open()
        until("the empty row to go") { rowName("Nothing") == null && rowName("Ones") != null }
        val screen = rule.onRoot().fetchSemanticsNode().size.height
        val before = rowName("Ones")!!.start
        val tops = ArrayList<Float>()
        for (row in listOf("Ones", "Twos", "Threes", "Fours")) {
            go(Key.DirectionDown, row)
            val card = card("$row film")!!
            val name = rowName(row) ?: throw AssertionError("$row: its name isn't there")
            assertTrue("$row: its name $name is above its cards $card", name.endInclusive <= card.top)
            // (The list starts there. The line's first dp or two are empty.)
            assertTrue("$row: its whole name $name is below the buttons", name.start >= px(260.dp))
            assertTrue("$row: the whole card $card is on a screen of $screen", card.bottom <= screen)
            tops += name.start
        }
        assertTrue("every row stays in the same place: $tops", tops.max() - tops.min() < px(1.dp))
        assertTrue("going down to the first one hardly moves it: $before, ${tops[0]}", kotlin.math.abs(before - tops[0]) < px(5.dp))
        go(Key.DirectionUp, "Threes"); go(Key.DirectionUp, "Twos"); go(Key.DirectionUp, "Ones")
    }

    /** An addon that's asleep doesn't stand between you and the rows below it; its row is there once it's awake. */
    @Test fun aSlowRowStepsAside() {
        rows("Ones" to 8, "Slow" to 5, "Twos" to 8, "Threes" to 8)
        val a = addons["Rows"]
        a.answer("/catalog/movie/home-Slow.json", JSONObject().put("metas", JSONArray(listOf(JSONObject().put("id", "homeSlow1").put("type", "movie").put("name", "Slow film 1")))).toString(), afterMs = 6_000)
        val asked = System.currentTimeMillis()
        open()
        go(Key.DirectionDown, "Ones")
        until("the rows below") { a.asked.any { "Threes" in it } }
        go(Key.DirectionDown, "Twos")
        assertTrue("(before the slow one came)", System.currentTimeMillis() - asked < 6_000)
        val name = rowName("Twos")!!.start
        until("the slow row") { HomeRows.initial(slow()) != null }
        rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        assertTrue("nothing moves when it comes", card("Twos film") != null)
        assertEquals(name, rowName("Twos")!!.start, 1f)
        go(Key.DirectionUp, "Slow")
        go(Key.DirectionDown, "Twos"); go(Key.DirectionDown, "Threes")
    }

    private fun slow() = HomeRows.forTab(app.kinostash.android.Core.addons.addons.value, "").single { "Slow" in it.key }

    /** The same when it's the very first one: the others come up, and it takes its place on top. */
    @Test fun evenTheFirstRow() {
        rows("Slow" to 1, "Ones" to 8, "Twos" to 8)
        val a = addons["Rows"]
        a.answer("/catalog/movie/home-Slow.json", JSONObject().put("metas", JSONArray(listOf(JSONObject().put("id", "homeSlow1").put("type", "movie").put("name", "Slow film 1")))).toString(), afterMs = 6_000)
        rule.setContent { KinostashTheme { TvHome(TvNav()) } }
        until("its name, while it's awaited") { rowName("Slow") != null }
        assertEquals("nothing else yet", null, rowName("Ones"))
        until("the others") { rowName("Ones") != null && rowName("Slow") == null }
        until("Play") { card("Play") != null }
        until("the slow row") { rowName("Slow") != null }
        go(Key.DirectionDown, "Slow"); go(Key.DirectionDown, "Ones")
    }
}
