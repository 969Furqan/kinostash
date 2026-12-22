package app.kinostash.desktop

import app.kinostash.android.data.OwnLinks
import app.kinostash.android.data.OwnLinks.Copy
import app.kinostash.android.data.OwnLinks.Link
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.TorrentFile
import app.kinostash.android.data.TorrentInfo
import app.kinostash.android.player.PlayRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The links you opened yourself: what's kept of them, and that their copies come first. */
class OwnLinksTest {
    private val platform = TestPlatform("own-links")
    private val a = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val b = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

    private fun film(hash: String, name: String = "Dune.2021.720p.mkv") =
        Link(Copy(hash, null, listOf("udp://t.example:80"), name), name, "tt1160419", "movie", mapOf("tt1160419" to TorrentFile(1, name, 2_000_000_000)))

    @Test fun aCopyFromALinkIsKeptAndPlayable() {
        OwnLinks(platform).add(film(a))
        val links = OwnLinks(platform) // the app starts again
        val s = links.streams("tt1160419").single()
        assertEquals(listOf(a, 1, "Dune.2021.720p.mkv", "Your link"), listOf(s.infoHash, s.fileIdx, s.filename, s.addonName))
        assertEquals(listOf("tracker:udp://t.example:80"), s.trackers)
        assertEquals("720p", s.quality); assertTrue(s.own); assertTrue(s.description, "1.86 GB" in s.description)
        assertTrue(links.hasCopy("tt1160419")); assertFalse(links.hasCopy("tt0000001")); assertTrue(links.has(film(a)))
    }

    @Test fun theLinkOpenedLastIsFirstAndOneCanBeForgotten() {
        val links = OwnLinks(platform); var told = 0
        links.onChange = { told++ }
        links.add(film(a)); links.add(film(b, "Dune.2021.480p.mkv")); links.add(film(a))
        assertEquals(listOf(a, b), links.streams("tt1160419").map { it.infoHash })
        val s = links.streams("tt1160419").first()
        assertTrue(links.canForget(s, "tt1160419")); assertFalse(links.canForget(s.copy(addonName = "Torrentio"), "tt1160419"))
        links.forget(s)
        assertEquals(listOf(b), links.streams("tt1160419").map { it.infoHash }); assertEquals(4, told)
    }

    @Test fun itComesFirstAndPlayTakesIt() {
        val better = StreamItem("Torrentio", "Torrentio 2160p", "Dune.2021.2160p.mkv\n👤 900 💾 20 GB", "cc".repeat(20), 0, null, emptyList(), "Dune.2021.2160p.mkv")
        val own = StreamItem("Your link", "Your link", "Dune.2021.480p.mkv", a, 0, null, emptyList(), "Dune.2021.480p.mkv")
        val list = StreamAggregator.aggregate(listOf(better, own))
        assertEquals(listOf(a, better.infoHash), list.map { it.infoHash })
        for (q in QualityPref.entries) assertEquals(q.name, a, StreamPicker.pick(list, q)?.infoHash)
        // An addon knows the very same copy: one entry, with how many people share it.
        val same = StreamAggregator.aggregate(listOf(better, StreamItem("Torrentio", "Torrentio 480p", "Dune.2021.480p.mkv\n👤 12 💾 1 GB", a, 0, null, emptyList(), "Dune.2021.480p.mkv"), own))
        assertEquals(2, same.size); assertTrue(same.first().own); assertEquals(12, same.first().seeders); assertEquals("Your link + Torrentio", same.first().addonName)
    }

    @Test fun aLinkWithoutATitleHasAPageOfItsOwn() {
        val copy = Copy(a, null, name = "Calculus.Course.1080p")
        val page = OwnLinks.pageOf(copy)
        assertTrue(OwnLinks.isOwn(page)); assertTrue(OwnLinks.isOwn("$page:3")); assertFalse(OwnLinks.isOwn("tt1160419"))
        val files = listOf(TorrentFile(4, "Calculus/Lecture 1 Limits.mp4", 900), TorrentFile(2, "Calculus/Lecture 2 Continuity.mp4", 900))
        val links = OwnLinks(platform)
        links.add(Link(copy, "Calculus.Course.1080p", page, "series", files.associateBy { "$page:${it.idx}" }))
        val m = OwnLinks(platform).meta(page)!!
        assertEquals("Calculus Course" to "series", m.name to m.type)
        assertEquals(listOf("Lecture 1 Limits" to 1, "Lecture 2 Continuity" to 2), m.videos.map { it.title to it.episode })
        assertEquals(4, links.streams(m.videos[0].id).single().fileIdx)
        // Its page is all there is of it: that copy can't be taken away from it.
        assertFalse(links.canForget(links.streams(m.videos[0].id).single(), page))
        assertTrue(links.shareable(page)!!.startsWith("magnet:?xt=urn:btih:$a"))
        assertNull(links.meta("link:nothing"))
    }

    @Test fun oneFromAnotherDeviceIsLearnt() {
        val links = OwnLinks(platform); val page = OwnLinks.pageOf(Copy(a, null))
        val s = StreamItem("Your link", "Your link", "x", a, 4, null, listOf("tracker:udp://t.example:80", "dht:$a"), "Calculus/Lecture 1.mp4")
        fun sent(videoId: String, s: StreamItem, id: String = page) = links.learn(PlayRequest(s, "Lecture", "series", id, videoId, "Calculus Course", null, null))
        sent("$page:4", s); sent("$page:2", s.copy(fileIdx = 2, filename = "Calculus/Lecture 2.mp4"))
        assertEquals("Calculus Course" to 2, links.meta(page)!!.run { name to videos.size })
        assertEquals(2, links.streams("$page:2").single().fileIdx); assertEquals(listOf("tracker:udp://t.example:80"), links.streams("$page:2").single().trackers)
        // A title everyone knows needs nothing of the kind.
        sent("tt1160419", s, "tt1160419")
        assertFalse(links.hasCopy("tt1160419"))
    }

    @Test fun aDamagedFileIsNoProblem() {
        File(platform.profileDir, "own_links.json").apply { parentFile.mkdirs(); writeText("""[{"hash":"$a","name":"x","title":"tt1","type":"movie","copies":[]},{"broken":true},7]""") }
        val links = OwnLinks(platform)
        assertTrue(links.has(Link(Copy(a, null), "x", "tt1", "movie", emptyMap()))); links.add(film(b)); assertTrue(OwnLinks(platform).has(film(b)))
    }

    @Test fun whatsInATorrent() {
        val t = TorrentInfo.from(
            """{"name":"Show.S02.1080p","files":[{"path":"Show.S02/Show.S02E10.mkv","length":900000000},{"path":"Show.S02/Show.S02E2.mkv","length":800000000},{"path":"Show.S02/Sample/sample.mkv","length":90000000},
               {"path":"Show.S02/RARBG.com.mp4","length":1000000},{"path":"Show.S02/Show.S02E2.srt","length":70000}]}""",
        )!!
        assertEquals(5, t.files.size); assertEquals(listOf(1, 0), t.videos.map { it.idx })
        assertNull(TorrentInfo.from("")); assertNull(TorrentInfo.from("""{"error":"x"}""")); assertNull(TorrentInfo.from("""{"name":"x","files":[]}"""))
    }
}
