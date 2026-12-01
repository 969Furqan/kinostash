package app.kinostash.android

import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchedBitfield
import org.junit.Assert.assertEquals
import org.junit.Test

/** Vectors from stremio-core's own watched_bitfield tests. */
class WatchedBitfieldTest {
    private val ids9 = (1..9).map { "tt2934286:1:$it" }

    @Test fun decodesStremioValue() {
        assertEquals((1..5).map { "tt2934286:1:$it" }.toSet(), WatchedBitfield.decode("tt2934286:1:5:5:eJyTZwAAAEAAIA==", ids9))
    }

    @Test fun shiftsWhenEpisodesAreInsertedBeforeTheAnchor() {
        val withSpecial = listOf("tt2934286:0:1") + ids9
        assertEquals((1..5).map { "tt2934286:1:$it" }.toSet(), WatchedBitfield.decode("tt2934286:1:5:5:eJyTZwAAAEAAIA==", withSpecial))
    }

    @Test fun roundTripsAndUsesStremioAnchor() {
        val watched = setOf("tt2934286:1:1", "tt2934286:1:3", "tt2934286:1:7")
        val s = WatchedBitfield.encode(watched, ids9)
        assert(s.startsWith("tt2934286:1:7:7:")) { s }
        assertEquals(watched, WatchedBitfield.decode(s, ids9))
        val idsWith24 = (1..24).map { "tt7767422:3:$it" }
        // Anchor "ep 8 at length 24": the 24 set bits end at episode 8, so episodes 1–8 are watched.
        assertEquals(idsWith24.take(8).toSet(), WatchedBitfield.decode("tt7767422:3:8:24:eJz7//8/AAX9Av4=", idsWith24))
    }

    @Test fun ordersLikeStremio() {
        fun v(id: String, s: Int?, e: Int?) = Video(id, id, s, e, null, null)
        val order = WatchedBitfield.stremioOrder(listOf(v("b", 1, 2), v("sp", 0, 1), v("a", 1, 1), v("x", null, null), v("c", 2, 1)))
        assertEquals(listOf("x", "sp", "a", "b", "c"), order)
    }
}
