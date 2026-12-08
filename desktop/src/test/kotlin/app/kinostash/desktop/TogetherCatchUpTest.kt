package app.kinostash.desktop

import app.kinostash.android.data.Video
import app.kinostash.android.groups.Ep
import app.kinostash.android.groups.TogetherShow
import org.junit.Assert.assertEquals
import org.junit.Test

class TogetherCatchUpTest {
    private val eps = (1..2).flatMap { s -> (1..4).map { e -> Video("tt1:$s:$e", "E$e", s, e, null, null) } }
    private fun show(point: String?, me: String?) = TogetherShow("series", "tt1", "Show", null, "x",
        point?.let { Ep.of(it) }, listOfNotNull(me?.let { "me" to Ep.of(it)!! }).toMap())

    @Test fun listsEpisodesBetweenMineAndTheGroups() {
        val t = show("tt1:2:1", "tt1:1:2")
        val missed = t.catchUp(eps, "me")
        assertEquals(listOf("tt1:1:3", "tt1:1:4", "tt1:2:1"), missed.map { it.id })
        assertEquals("S1E3–S2E1", t.rangeLabel(missed))
    }

    @Test fun nothingWhenCaughtUpOrAhead() {
        assertEquals(emptyList<Video>(), show("tt1:1:3", "tt1:1:3").catchUp(eps, "me"))
        assertEquals(emptyList<Video>(), show("tt1:1:3", "tt1:2:2").catchUp(eps, "me"))
        assertEquals(emptyList<Video>(), show(null, null).catchUp(eps, "me"))
    }

    @Test fun neverStartedMeansFromTheFirstEpisode() {
        assertEquals(listOf("tt1:1:1", "tt1:1:2"), show("tt1:1:2", null).catchUp(eps, "me").map { it.id })
    }
}
