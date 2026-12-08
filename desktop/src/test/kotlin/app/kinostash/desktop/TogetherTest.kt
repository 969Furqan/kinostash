package app.kinostash.desktop

import app.kinostash.android.data.Video
import app.kinostash.android.groups.Ep
import app.kinostash.android.groups.TogetherShow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherTest {
    private fun v(s: Int, e: Int) = Video("tt9:$s:$e", "Ep $e", s, e, null, null)
    private val eps = listOf(v(1, 1), v(1, 2), v(1, 3), v(2, 1), v(2, 2), v(0, 1))

    @Test fun episodesOrderAcrossSeasons() {
        assertEquals(Ep("tt9:2:5", 2, 5), Ep.of("tt9:2:5"))
        assertEquals(Ep("kitsu:7:12", 1, 12), Ep.of("kitsu:7:12"))
        assertNull(Ep.of("tt9"))
        assertTrue(Ep.of("tt9:2:1")!! > Ep.of("tt9:1:10")!!)
    }

    @Test fun nextTogetherAndWhereYouAre() {
        val fresh = TogetherShow("series", "tt9", "Show", null, "a", null, emptyMap())
        assertEquals("tt9:1:1", fresh.nextTogether(eps)?.id) // specials (season 0) don't count
        val t = fresh.copy(point = Ep.of("tt9:1:3"), members = mapOf("me" to Ep.of("tt9:2:2")!!, "ben" to Ep.of("tt9:1:3")!!))
        assertEquals("tt9:2:1", t.nextTogether(eps)?.id)
        assertEquals("You're ahead on your own, at S2E2", t.yourPosition("me"))
        assertEquals("You're caught up", t.yourPosition("ben"))
        assertEquals("You haven't watched any yet", t.yourPosition("new"))
        assertNull(t.copy(point = Ep.of("tt9:2:2")).nextTogether(eps))
    }
}
