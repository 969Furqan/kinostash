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
        // What only looks like one: how the file ends, the theatrical cut, traditional Chinese subtitles, a scan of the film itself.
        assertFalse(StreamAggregator.isJunk(torrent("Some.Film.2001.1080p", "Some.Film.2001.1080p.ts")))
        assertFalse(StreamAggregator.isJunk(torrent("Some Film Remastered.m2ts", null)))
        assertFalse(StreamAggregator.isJunk(torrent("Some.Film.1991.TC.UHD.2160p.REMUX.HDR10", null)))
        assertFalse(StreamAggregator.isJunk(torrent("Some Film 1991 35mm Film Scan Telecine 1080p", null)))
        assertFalse(StreamAggregator.isJunk(torrent("[Group][斗破苍穹][Doupo Cangqiong][01][1080P][TC]", null)))
        assertFalse(StreamAggregator.isJunk(torrent("[Group] Some Show - 01 [1080p][SC&TC]", null)))
        assertTrue(StreamAggregator.isJunk(torrent("Some.Film.2010.480p.TC.LiNE.XviD", "Some.Film.2010.480p.TC.LiNE.XviD.avi")))
        assertTrue(StreamAggregator.isJunk(torrent("Some.Film.2024.1080p.TS.x264", "Some.Film.2024.1080p.TS.x264.mkv")))
        assertTrue(StreamAggregator.isJunk(torrent("Some Film 2012 [BluRay Screener][Spanish]", null)))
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

    @Test fun sleepTimerFromAnEarlierSessionDoesntPauseTheNextVideo() {
        val t = app.kinostash.android.player.SleepTimer
        t.setMinutes(30, now = 0)
        assertFalse(t.consumeIfDue(now = 29 * 60_000L))
        assertTrue(t.consumeIfDue(now = 30 * 60_000L + 300))   // due while playing: pause
        t.setMinutes(30, now = 0)
        assertFalse(t.consumeIfDue(now = 90 * 60_000L))        // ran out with no player open: dropped
        assertEquals(null, t.mode.value)
    }

    @Test fun utf16SubtitlesAreRead() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\nHéllo\n"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals(text, app.kinostash.android.player.SubtitleText.decode(le))
        assertEquals(text, app.kinostash.android.player.SubtitleText.decode(be))
        assertEquals(text, app.kinostash.android.player.SubtitleText.decode(("\uFEFF" + text).toByteArray()))
    }

    @Test fun smartDownloadsSkipUndatedEpisodes() {
        fun v(e: Int, released: String?) = app.kinostash.android.data.Video("tt1:1:$e", "E$e", 1, e, released, null)
        val meta = app.kinostash.android.data.MetaDetail("tt1", "series", "Show", null, null, null, null, null, null, emptyList(), null,
            listOf(v(1, "2020-01-01T00:00:00.000Z"), v(2, "2020-01-08T00:00:00.000Z"), v(3, null), v(4, "2099-01-01T00:00:00.000Z")))
        assertEquals(listOf("tt1:1:2"), app.kinostash.android.downloads.SmartDownloads.nextEpisodes(meta, "tt1:1:1", 3).map { it.id })
    }
}
