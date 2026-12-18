package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.LibraryWatch
import app.kinostash.android.data.TvLink
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.player.ResumePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for issues the code review found. */
class ReviewFixesTest {
    @Test fun animeIdsWithAColonCountAsStarted() {
        val items = listOf(LibraryItem("kitsu:1234", "series", "A", null, 1), LibraryItem("tt1", "series", "B", null, 2))
        val s = LibraryWatch.states(items, emptyList(), setOf("kitsu:1234:5", "tt1:1:1"), emptyMap())
        assertTrue(s["kitsu:1234"]!!.started)
        assertTrue(s["tt1"]!!.started)
        assertFalse(LibraryWatch.states(items, emptyList(), setOf("kitsu:9:1"), emptyMap())["kitsu:1234"]!!.started)
    }

    @Test fun pairingRoomIdIsntACheapHashOfTheCode() {
        val (id, key, token) = TvLink.pairingRoom("K7QP4XMA")
        assertTrue(id.matches(Regex("[A-Za-z0-9_-]{16,64}"))) // a valid relay room id
        assertEquals(32, key.size); assertTrue(token.length >= 32)
        val cheap = app.kinostash.android.data.RelayRoom.b64(java.security.MessageDigest.getInstance("SHA-256").digest("kinostash-pair:K7QP4XMA".toByteArray())).take(24)
        assertTrue(id != cheap)
    }

    @Test fun resumeIsThePersonsOwnThenHandedOver() {
        runCatching { Core.init(TestPlatform("resume")) }
        // Handed over (Play on TV): used once, by that video if it's the next to start.
        ResumePoint.startNextAt("tt7", 1_500_000)
        assertEquals(1_500_000L, ResumePoint.of("tt7", null, autoResume = true))
        assertEquals(0L, ResumePoint.of("tt7", null, autoResume = true))
        // Something else started first: the handover is dropped, not kept for later.
        ResumePoint.startNextAt("tt7", 1_500_000)
        assertEquals(0L, ResumePoint.of("tt8", null, autoResume = true))
        assertEquals(0L, ResumePoint.of("tt7", null, autoResume = true))
        // Their own history wins over anything else.
        Core.history.update(WatchEntry("tt7", "tt7", "movie", "A", null, null, 300_000, 6_000_000, 1), force = true)
        assertEquals(300_000L, ResumePoint.of("tt7", "dl1", autoResume = true))
        assertEquals(0L, ResumePoint.of("tt7", "dl1", autoResume = false))
    }

    @Test fun noSkipOfferWhileResuming() {
        val sk = app.kinostash.android.player.SkipSession("tt1", "tt1:1:2", kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        sk.segments.value = listOf(app.kinostash.android.player.SkipSegment(app.kinostash.android.player.SkipSegment.Kind.INTRO, 0, 90_000))
        sk.resumingAt(12 * 60_000L)
        // Loaded (length known) but still reading 0:00 on the way to 12:00: nothing offered.
        sk.onProgress(0, 24 * 60_000L)
        assertEquals(null, sk.offer(0, 24 * 60_000L))
        // Arrived; later seeking back into the intro offers it again.
        sk.onProgress(12 * 60_000L, 24 * 60_000L)
        assertEquals(app.kinostash.android.player.SkipSegment.Kind.INTRO, sk.offer(30_000, 24 * 60_000L)?.kind)
    }
}
