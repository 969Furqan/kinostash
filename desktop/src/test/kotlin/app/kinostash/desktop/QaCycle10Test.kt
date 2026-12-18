package app.kinostash.desktop

import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QaCycle10Test {
    private fun torrent(desc: String, file: String? = null, hash: String = desc.hashCode().toString()) =
        StreamItem("Torrentio", "Torrentio\n" + (Regex("""\d{3,4}p""").find(desc)?.value ?: ""), desc, hash, null, null, emptyList(), file)

    @Test fun aFilmCalledCamIsntJunk() {
        assertFalse(StreamAggregator.isJunk(torrent("Cam.2018.1080p.WEB-DL.x264\n👤 40", "Cam.2018.1080p.WEB-DL.x264.mkv")))
        assertFalse(StreamAggregator.isJunk(torrent("Sample.2023.1080p.BluRay", null)))
        assertFalse(StreamAggregator.isJunk(torrent("1917.2019.2160p.UHD", null)))
        assertTrue(StreamAggregator.isJunk(torrent("Some.Film.2024.HDCAM.x264", null)))
        assertTrue(StreamAggregator.isJunk(torrent("Cam.2018.TS.x264", null)))
        assertTrue(StreamAggregator.isJunk(torrent("Some Film HDTS no year", null)))
        assertTrue(StreamAggregator.isJunk(torrent("Some.Film.2024.1080p", "Some.Film.2024.1080p.Sample.mkv")))
    }

    @Test fun unknownSeedersArentThin() {
        val noCount = torrent("Film.2020.1080p.WEB 💾 2 GB", hash = "a")
        val p720 = torrent("Film.2020.720p.WEB 👤 50", hash = "b")
        assertEquals(noCount, StreamPicker.pick(listOf(noCount, p720), QualityPref.of(app.kinostash.android.data.VideoQuality.P1080)))
        val thin = torrent("Film.2020.1080p.WEB 👤 1", hash = "c")
        assertEquals(p720, StreamPicker.pick(listOf(thin, p720), QualityPref.of(app.kinostash.android.data.VideoQuality.P1080)))
    }

    @Test fun oneBadItemDoesntLoseTheRest() {
        val m = JSONObject("""{"id":"x","name":"X","version":"1","resources":["stream"],"types":["movie"],
            "catalogs":[null,{"type":"movie","id":"top","name":"Top","extra":["search",{"name":"genre","options":["A"]}]}]}""")
        val a = AddonClient.parseManifest("https://x.test/manifest.json", m)
        assertEquals(1, a.catalogs.size)
        assertTrue(a.catalogs[0].supportsSearch)
        assertEquals(listOf("A"), a.catalogs[0].genres)
    }

    @Test fun shortVideosArentFinishedAtTheStart() {
        fun e(pos: Long, dur: Long) = app.kinostash.android.data.WatchEntry("v", "v", "movie", "V", null, null, pos, dur, 1)
        assertFalse(e(0, 120_000).finished)
        assertFalse(e(60_000, 120_000).finished)
        assertTrue(e(100_000, 120_000).finished)
        assertTrue(e(43 * 60_000, 45 * 60_000).finished)  // credits of an episode
        assertFalse(e(40 * 60_000, 45 * 60_000).finished)
        assertTrue(e(22 * 60_000 - 90_000, 22 * 60_000).finished) // anime ending song
    }
}
