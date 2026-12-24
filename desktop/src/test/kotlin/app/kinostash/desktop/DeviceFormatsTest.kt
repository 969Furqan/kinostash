package app.kinostash.desktop

import app.kinostash.android.data.DeviceFormats
import app.kinostash.android.data.Look
import app.kinostash.android.data.Look.Codec
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.SourceFallback
import app.kinostash.android.player.SourceFallback.Reason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Copies in formats this device can't show: recognised by their names, picked last, and what comes after one of them. */
class DeviceFormatsTest {
    @Before @After fun fresh() { DeviceFormats.decoders = null; DeviceFormats.own = null; DeviceFormats.prefs = null; DeviceFormats.forget() }

    /** A phone whose chip doesn't know ten bits a colour, nor AV1. */
    private fun modestPhone() { DeviceFormats.decoders = { l -> l.codec != Codec.AV1 && l.deep != true } }

    private var n = 0
    private fun copy(file: String, seeds: Int, title: String = file, quality: String = "1080p") =
        StreamItem("Torrentio", "Torrentio $quality", "$title\n" + (if (title == file) "" else "$file\n") + "👤 $seeds 💾 900 MB ⚙️ NyaaSi", "%040x".format(++n), 0, null, emptyList(), file)

    private fun look(file: String, title: String = file) = copy(file, 5, title).look.let { it.codec to it.deep }

    @Test fun whatTheNamesSay() {
        assertEquals(Codec.HEVC to true, look("Renegade.Immortal.S01E115.2023.2160p.WEB-DL.H265.10bit.DDP2.0.mkv"))
        assertEquals(Codec.HEVC to true, look("[Raze] To Be Hero X - 08 x265 10bit 1080p 143.8561fps.mkv"))
        assertEquals(Codec.HEVC to true, look("Link Click - S01E01 - Emma.mkv", "Link Click (Season 1-2 + OVAs) [BD][1080p][HEVC 10bit x265][Tri Audio][Tenrai-Sensei]"))
        assertEquals(Codec.HEVC to true, look("[AniArchive] Wanmei Shijie Juchang Ban - 01 [www][3840x1636][HEVC 10-bit].mkv"))
        assertEquals(Codec.HEVC to false, look("[MxT] Battle Through the Heavens - S05E20 [Web.4K.SDR.HEVC.8bit.AAC.eAC3].mkv"))
        assertEquals(Codec.HEVC to null, look("[YueHuang] Shrouding the Heavens - 050 [1080p.HEVC.AAC].mkv"))
        assertEquals(Codec.HEVC to null, look("神印王座.Throne.of.Seal.S01E01.2022.2160p.WEB-DL.AAC.H265-ZeroTV.mkv"))
        assertEquals(Codec.HEVC to true, look("Film.2022.2160p.HDR10Plus.H.265-X.mkv"))
        assertEquals(Codec.HEVC to true, look("Film.2022.2160p.DV.x265-X.mkv"))
        assertEquals(Codec.AVC to null, look("[GM-Team][国漫][斗破苍穹 第5季][Fights Break Sphere Ⅴ][2022][219][AVC][GB][1080P].mp4"))
        assertEquals(Codec.AVC to null, look("Douluo Dalu - 010 (1080p) [WEBRip] [x264] [BlueSilverSect].mp4"))
        assertEquals(Codec.AVC to null, look("LINK CLICK S04E12 Welcome Home 1080p CR WEB-DL AAC2.0 H.264-VARYG.mkv"))
        assertEquals(Codec.AVC to true, look("[Group] Old Anime - 01 [Hi10P 1080p].mkv"))
        assertEquals(Codec.AV1 to null, look("[SanKyuu] Grandmaster of Demonic Cultivation S01E02 [BD 1080p AV1 OPUS].mkv"))
        assertEquals(null to null, look("[SubsPlease] Renegade Immortal - 01 (1080p) [2FC14EBD].mkv"))
        // The file knows better than the pack it's in.
        assertEquals(Codec.AVC to null, look("Show.S01E01.1080p.x264.mkv", "Show S01-S03 1080p x265"))
        // Both: that says nothing. Nor do numbers and names that only look like it.
        assertEquals(null to null, look("Show - 01.mkv", "Show S01 x264 & x265"))
        assertEquals(null to null, look("[ABC] Show - 265 [110bits] Davi.mkv"))
    }

    @Test fun theOneThatShowsIsPicked() {
        val ten = copy("Renegade Immortal - 171 [2160p HEVC 10bit].mkv", 76, quality = "4k"); val ten1080 = copy("[HuangSubs] Renegade Immortal - 171 [1080p HEVC 10bit AAC].mkv", 50)
        val avc = copy("[GM-Team][国漫][仙逆][Renegade Immortal][2023][171][AVC][GB][1080P].mp4", 12); val av1 = copy("Renegade Immortal 171 1080p AV1.mkv", 40)
        val all = listOf(ten, ten1080, av1, avc)
        assertEquals("everything plays: the best shared", ten, StreamPicker.pick(all, QualityPref.BEST))
        modestPhone()
        assertEquals(avc, StreamPicker.pick(all, QualityPref.BEST)); assertEquals(avc, StreamPicker.pick(all, QualityPref.HIGHEST)); assertEquals(avc, StreamPicker.pick(all, QualityPref.of(VideoQuality.P2160)))
        assertEquals("to download, too", avc, StreamPicker.pick(all, QualityPref.BEST, forDownload = true, maxBytes = 5_000_000_000))
        assertEquals("with nothing else, one that may not show", ten1080, StreamPicker.pick(listOf(ten1080, av1), QualityPref.of(VideoQuality.P1080)))
        assertEquals("in the list those that don't show come last", listOf(avc, ten, ten1080, av1), StreamAggregator.aggregate(all))
        val said = copy("[SubsPlease] Renegade Immortal - 171 (1080p).mkv", 30)
        assertEquals("one that doesn't say is mostly fine", said, StreamPicker.pick(all + said, QualityPref.BEST))
    }

    @Test fun afterOneThatDidntShowComesAnotherFormat() {
        // (Its decoders said yes to everything, and the first one failed all the same.)
        val a = copy("Show - 01 [1080p HEVC 10bit].mkv", 90); val b = copy("Show - 01 [1080p x265 10-bit].mkv", 80); val c = copy("Show - 01 [1080p x265].mkv", 70); val d = copy("Show - 01 [1080p x264].mkv", 8); val eight = copy("Show - 01 [1080p HEVC 8bit].mkv", 6)
        val f = SourceFallback(); val all = listOf(a, b, c, d, eight)
        DeviceFormats.notHere(a, a.look)
        assertEquals(d, f.choose(all, a, QualityPref.BEST, Reason.NOT_HERE))
        assertEquals("that's no switch to count", 0, f.switches)
        assertTrue("HEVC with eight bits may still do", DeviceFormats.shows(eight)); assertFalse("one that doesn't say has ten, mostly", DeviceFormats.shows(c))
        DeviceFormats.notHere(d, Look(Codec.AVC, null, VideoQuality.P1080))
        assertEquals(eight, f.choose(all, d, QualityPref.BEST, Reason.NOT_HERE))
        DeviceFormats.notHere(eight, eight.look)
        assertNull("none left that could", f.choose(all, eight, QualityPref.BEST, Reason.NOT_HERE))
        assertTrue("smaller ones may be easier", DeviceFormats.shows(copy("Show - 01 [720p x264].mkv", 3, quality = "720p")))
    }

    @Test fun whatTheAppDecodesItself() {
        val platform = TestPlatform("own"); DeviceFormats.prefs = platform.prefs("formats")
        val ten = copy("Show - 01 [1080p HEVC 10bit].mkv", 90); val four = copy("Show - 01 [2160p HEVC 10bit].mkv", 95, quality = "2160p"); val small = copy("Show - 01 [720p HEVC 10bit].mkv", 9, quality = "720p"); val avc = copy("Show - 01 [1080p x264].mkv", 8)
        modestPhone()
        DeviceFormats.own = { l -> l.codec == Codec.HEVC && l.quality != VideoQuality.P2160 }
        assertEquals("the one that takes no effort", avc, StreamPicker.pick(listOf(four, ten, small, avc), QualityPref.BEST))
        assertEquals("but not when hardly anybody shares it", ten, StreamPicker.pick(listOf(four, ten, small, avc.copy(description = avc.description.replace("👤 8", "👤 1"))), QualityPref.BEST))
        val poor = copy("Show - 01 [480p x264].mkv", 300, quality = "480p")
        assertEquals("nor when it's a worse picture", ten, StreamPicker.pick(listOf(four, ten, small, poor), QualityPref.of(VideoQuality.P1080))); assertEquals("which may be what you want", poor, StreamPicker.pick(listOf(four, ten, small, poor), QualityPref.of(VideoQuality.P480)))
        assertEquals("without it, one the app can do", ten, StreamPicker.pick(listOf(four, ten, small), QualityPref.BEST)); assertEquals("what's too much for it only when there's nothing else", four, StreamPicker.pick(listOf(four), QualityPref.BEST))
        assertTrue(DeviceFormats.plays(ten)); assertFalse(DeviceFormats.shows(ten)); assertFalse(DeviceFormats.plays(four)); assertEquals("the ones that play first", listOf(ten, avc, small, four), StreamAggregator.aggregate(listOf(four, small, ten, avc)))
        // It's too slow for that here: a smaller one, now and next time.
        DeviceFormats.tooSlow(ten.look)
        assertEquals(small, SourceFallback().choose(listOf(four, ten, small), ten, QualityPref.BEST, Reason.NOT_HERE)); assertEquals(small, StreamPicker.pick(listOf(four, ten, small), QualityPref.BEST))
        platform.prefs("formats").edit().putString("too_much", "1080p|${System.currentTimeMillis() / 86_400_000 - 31}").apply()
        assertTrue("a month later it's tried again", DeviceFormats.plays(ten))
        // The chip said it could, and couldn't: the app does those from now on.
        DeviceFormats.decoders = { true }; assertTrue(DeviceFormats.shows(ten))
        assertTrue(DeviceFormats.deviceFails(Look(Codec.HEVC, true, VideoQuality.P1080))); assertFalse("known already", DeviceFormats.deviceFails(Look(Codec.HEVC, true, VideoQuality.P1080)))
        assertFalse(DeviceFormats.shows(ten)); assertTrue(DeviceFormats.plays(ten)); assertTrue(DeviceFormats.shows(small)); assertTrue(DeviceFormats.shows(avc))
    }

    @Test fun aPacksOtherEpisodesAreNoDifferent() {
        val platform = TestPlatform("formats"); DeviceFormats.prefs = platform.prefs("formats")
        val first = copy("Show - 01.mkv", 200, "Show 01-26 batch"); val next = first.copy(fileIdx = 1, filename = "Show - 02.mkv"); val other = copy("Other - 02.mkv", 5)
        assertEquals(next, StreamPicker.pick(listOf(next, other), QualityPref.BEST))
        DeviceFormats.notHere(first, null)
        assertEquals(other, StreamPicker.pick(listOf(next, other), QualityPref.BEST))
        assertTrue(platform.prefs("formats").getString("torrents", null)!!.contains(first.infoHash!!))
    }
}
