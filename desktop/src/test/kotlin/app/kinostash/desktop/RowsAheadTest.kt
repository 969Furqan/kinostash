package app.kinostash.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.ui.FetchRowsAhead
import app.kinostash.android.ui.HomeRows
import app.kinostash.android.ui.rememberPageState
import app.kinostash.android.ui.rememberRowState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Home's rows are there when you get to them: what's in them is fetched before, and they're put together before they come in sight. */
class RowsAheadTest {
    @get:Rule val rule = createComposeRule()
    private val addons = FakeAddons()
    @Before fun setUp() { Core.init(TestPlatform("ahead")); app.kinostash.android.downloads.OfflineDownloads.init() }
    @After fun tearDown() { app.kinostash.desktop.ui.InThePauses.use(false); addons.close() }

    @Test fun theNextThreeAreFetched() {
        val n = 12
        val a = addons.addon("Ahead", """{"resources":["catalog"],"catalogs":[${(1..n).joinToString(",") { """{"type":"movie","id":"ahead$it","name":"Row $it"}""" }}]}""")
        for (i in 1..n) a.answer("/catalog/movie/ahead$i.json", if (i == 5) """{"metas":[]}""" else """{"metas":[{"id":"tt9801$i","type":"movie","name":"Film $i"}]}""")
        addons.install()
        val rows = HomeRows.forTab(Core.addons.addons.value, "").filter { "ahead" in it.key }
        assertEquals(n, rows.size)
        fun asked() = a.asked.mapNotNull { Regex("ahead(\\d+)").find(it)?.groupValues?.get(1)?.toInt() }
        val list = LazyListState()
        rule.setContent {
            Box(Modifier.height(210.dp).width(300.dp)) {
                LazyColumn(state = list) { items(rows, key = { it.key }) { Box(Modifier.height(100.dp).fillMaxWidth()) } }
                FetchRowsAhead(rows, "ahead", list)
            }
        }
        // Three are in sight; the three after them are fetched as well.
        rule.until("the next three") { asked().toSet() == (1..6).toSet() }
        rule.until("that the empty one is left out before you get there") { HomeRows.shown(rows, "ahead").none { "ahead5" in it.key } }
        assertNotNull("it's there at once", HomeRows.initial(rows[3]))
        rule.runOnIdle { runBlocking { list.scrollToItem(4) } }
        rule.until("the ones after those (the seventh comes in sight by itself)") { asked().containsAll(listOf(8, 9, 10)) }
        assertFalse("not all at once", asked().any { it > 10 })
        assertEquals("each only once", asked().distinct(), asked())
    }

    /** Everything you'll see of a row is put together before it comes in sight, not just its first two posters. */
    @Test fun aRowIsReadyBeforeItsSeen() {
        app.kinostash.desktop.ui.InThePauses.use()
        val made = java.util.Collections.synchronizedSet(HashSet<String>())
        lateinit var list: LazyListState
        rule.setContent {
            list = rememberPageState()
            Box(Modifier.height(210.dp).width(300.dp)) {
                LazyColumn(state = list) {
                    items(10) { r ->
                        LazyRow(state = rememberRowState(inSight = 5)) { items(12) { p -> SideEffect { made += "$r/$p" }; Box(Modifier.width(60.dp).height(100.dp)) } }
                    }
                }
            }
        }
        rule.waitForIdle()
        assertTrue("in sight: all that fits", (0..4).all { "0/$it" in made && "2/$it" in made })
        assertFalse("3/0" in made)
        // A bit further down: the next row is prepared in the pause after that.
        rule.runOnIdle { runBlocking { list.scrollBy(5f) } }
        rule.until("the next one, as much of it as will be seen") { (0..4).all { "3/$it" in made } }
        assertTrue("it isn't in sight yet", rule.runOnIdle { list.layoutInfo.visibleItemsInfo.last().index } == 2)
    }

    private suspend fun LazyListState.scrollBy(px: Float) = scroll { scrollBy(px) }
}
