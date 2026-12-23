package app.kinostash.desktop

import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.player.Cue
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.SubtitleChoices
import app.kinostash.android.player.SubtitleFit
import app.kinostash.android.player.SubtitleFit.Facts
import app.kinostash.android.player.SubtitleFit.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which subtitles are timed for the copy that's on, by real names of copies and subtitles. */
class SubtitleFitTest {
    private fun sub(release: String?, lang: String = "eng", id: String = release ?: "?") = SubtitleItem(id, "https://subs/$id", lang, release)
    private fun copy(file: String?, name: String = "", addon: String = "Torrentio 1080p") = StreamItem("Torrentio", addon, name, "hash", 0, null, emptyList(), file)

    @Test fun whatNamesSay() {
        fun read(vararg n: String?) = SubtitleFit.read(*n).let {
            listOfNotNull(it.source, it.service, it.groups.joinToString("+").ifEmpty { null }, it.cuts.joinToString("+").ifEmpty { null }, it.part?.let { p -> "CD$p" }, "SDH".takeIf { _ -> it.hearing }).joinToString(" ")
        }
        for ((name, facts) in listOf(
            "The.Matrix.1999.720p.HDDVD.DTS.x264-ESiR.ENG.srt" to "HD_DVD esir",
            "Breaking.Bad.S01.dvdrip.xvid-ORPHEUS" to "DVD orpheus",
            "Breaking.Bad.S01E01.720p.HDTV.x264-BiA" to "TV bia",
            "breaking.bad.s01e01.720p.brrip.x264-visionx" to "DISC visionx",
            "Breaking Bad Season 1 Episode 01 - Pilot" to "",
            "Breaking Bad (2008) - S01E01 - Pilot (1080p BluRay x265 Silence).mkv" to "DISC",
            "The.Last.of.Us.S01E03.Long.Long.Time.1080p.HMAX.WEB-DL.DDP5.1.Atmos.H.264-SMURF 1" to "WEB hmax smurf",
            "The.Last.of.Us.S01E03.2160p.HMAX.WEBRip.10Bit.DDP5.1.HDR.DoVi.H.265-HODL.mp4" to "WEB hmax hodl",
            "The.Last.of.Us.S01E03.1080p.MAX.WEB-DL.H.264-GRP" to "WEB hmax grp", "Barbie.2023.1080p.iT.WEB-DL.DDP5.1-FLUX" to "WEB it flux",
            "Oppenheimer.2023.1080p.BluRay.x264.AAC5.1-[YTS.MX]-GalaxyRG.Sdh" to "DISC galaxyrg+yts SDH",
            "Game.of.Thrones.S03E09.HDTV.x264-EVOLVE.HI.srt" to "TV evolve SDH", "Breaking Bad S01E01 Pilot.DVDRip.NonHI.cc.en.SNY" to "DVD",
            "The.Matrix.1999.iNTERNAL.DVDRip.XviD-DeLiTE.CD1.EN.srt" to "DVD CD1", "The.Matrix.1999.DVDrip.XviD.CD2-EDRP.srt" to "DVD edrp CD2", "The Matrix Cd1.srt" to "CD1", "ABCD1.2001.DVDRip" to "DVD",
            "Inception.2010.1080p.BrRip.x264.YIFY.mp4" to "DISC",
            "Avengers Endgame 2019 NEW 720p HDCAM x264-iMaX-iM@X" to "CINEMA",
            "Blade.Runner.1982.The.Final.Cut.UHD.BluRay.2160p.DDP.7.1.DV.HDR.x265-hallowed.mkv" to "DISC hallowed final",
            "Avatar.2009.Extended.Cut.BDRip.1080p-SOFCJ.mkv" to "DISC sofcj extended",
            "[SubsPlease] Sousou no Frieren - 05 (1080p) [A1B2C3D4].mkv" to "subsplease+a1b2c3d4",
            "Severance.S01E01.Good.News.About.Hell.1080p.ATVP.WEB-DL.DDP5.1.H.264-NTb" to "WEB atvp ntb",
            // The title isn't the source.
            "Cam.2018.1080p.WEB-DL.x264-GRP" to "WEB grp", "Mad Max Fury Road" to "", "Disney's Hulu Girl.1999.DVDRip" to "DVD", "The.DVD.Man.1996.HDTV.XviD-ABC" to "TV abc", "Uncut.Gems.2019.BluRay.x264-DEF" to "DISC def",
            null to "", "" to "", ".mkv" to "",
        )) assertEquals("$name", facts, read(name))
        assertEquals("only the addon's name for it says so", Source.DISC, SubtitleFit.of(copy("film.mkv", "Film", addon = "[RD] Comet 1080p BluRay")).source)
        assertEquals("what the file leaves out, its torrent says", "DISC silence", read("Breaking Bad S01E01 Pilot.mkv", "Breaking Bad S01 1080p BluRay x265 10bit AAC 5.1-Silence"))
    }

    @Test fun theOnesMadeForSuchACopyGoFirst() {
        val bb = listOf("Breaking.Bad.S01.dvdrip.xvid-ORPHEUS", "Breaking.Bad.S01E01.720p.HDTV.x264-BiA", "Breaking Bad - season 1", "breaking.bad.s01e01.720p.brrip.x264-visionx", "Breaking.Bad.S01E01.720p.WEB-DL.x264-NTb", "Breaking.Bad.S01E01.720p.BluRay.X264-REWARD").map { sub(it) }
        fun first(file: String, name: String = "") = SubtitleFit.sort(bb, SubtitleFit.of(copy(file, name))).first().release!!
        assertEquals("breaking.bad.s01e01.720p.brrip.x264-visionx", first("Breaking.Bad.S01E01.1080p.BluRay.x265-RARBG.mp4"))
        assertEquals("the same group's", "Breaking.Bad.S01E01.720p.BluRay.X264-REWARD", first("Breaking.Bad.S01E01.720p.BluRay.X264-REWARD.mkv"))
        assertEquals("Breaking.Bad.S01E01.720p.WEB-DL.x264-NTb", first("Breaking Bad S01E01.mkv", "Breaking Bad S01 2160p NF WEB-DL x265-GROUP"))
        assertEquals("Breaking.Bad.S01E01.720p.HDTV.x264-BiA", first("breaking.bad.s01e01.hdtv.xvid-lol.avi"))
        assertEquals("nothing known: as the addon sorted them", "Breaking.Bad.S01.dvdrip.xvid-ORPHEUS", first("Breaking Bad 01.mkv"))
        val end = listOf(sub("Avengers.Endgame.2019.1080p.BRRip.X264.AC3-EVO"), sub("Avengers.Endgame.2019.1080p.WEBRip.x264-[YTS.LT]"))
        assertEquals("the same group's, but from the disc", end[1], SubtitleFit.sort(end, SubtitleFit.of(copy("Avengers.Endgame.2019.1080p.WEB-DL.DDP5.1.x264-EVO.mkv"))).first())
        // The same streaming service's; another cut of the film last.
        val tlou = listOf(sub("The.Last.of.Us.S01E03.1080p.HMAX.WEB-DL.H.264-SMURF"), sub("The.Last.of.Us.S01E03.1080p.AMZN.WEB-DL.H.264-NTb"))
        assertEquals(tlou[1], SubtitleFit.sort(tlou, SubtitleFit.of(copy("The.Last.of.Us.S01E03.AMZN.WEB-DL.HEVC-Vyndros.mkv"))).first())
        val br = listOf(sub("Blade.Runner.1982.Directors.Cut.BluRay.x264-A"), sub("Blade.Runner.1982.BluRay.x264-B"), sub("Blade.Runner.1982.Final.Cut.BRRip.XviD-C"), sub("Blade.Runner.1982.HDCAM-D"))
        assertEquals(listOf("C", "B", "A", "D"), SubtitleFit.sort(br, SubtitleFit.of(copy("Blade.Runner.1982.The.Final.Cut.2160p.UHD.BluRay-X.mkv"))).map { it.release!!.takeLast(1) })
        // One half of the film, and one with all the sounds, go after the others for such a copy.
        val dvd = listOf(sub("F.1999.DVDRip-A", id = "1").copy(file = "F.1999.DVDRip.CD1-A.srt"), sub("F.1999.DVDRip-B", id = "2").copy(file = "F.1999.DVDRip-B.SDH.srt"), sub("F.1999.DVDRip-C", id = "3"), sub("F.1999.BluRay-D", id = "4"))
        assertEquals("CBAD", SubtitleFit.sort(dvd, SubtitleFit.of(copy("F.1999.DVDRip.XviD-X.avi"))).joinToString("") { it.release!!.takeLast(1) })
        assertEquals("the first half, when it's that", "1", SubtitleFit.sort(dvd, SubtitleFit.of(copy("F.1999.DVDRip.XviD.CD1-X.avi"))).first().id)
        assertEquals("one for this very file before all", br[3], SubtitleFit.sort(br, Facts(Source.DISC, exact = setOf(br[3].url))).first())
    }

    /** Lines every four seconds or so, [off] seconds late, running [speed] times as fast; [seed]: whose timing. */
    private fun lines(off: Double = 0.0, speed: Double = 1.0, seed: Int = 1, n: Int = 300): List<Cue> {
        val r = java.util.Random(seed.toLong()); var t = 60.0
        return (0 until n).map { t += 1.5 + r.nextDouble() * 5; val at = ((t * speed + off) * 1000).toLong(); Cue(at, at + 1_500, "line $it") }
    }

    @Test fun theyVoteOnWhichIsTimedWell() = runBlocking {
        val disc = Facts(Source.DISC)
        val read = ArrayList<String>()
        fun vote(vararg subs: Pair<SubtitleItem, List<Cue>?>) = runBlocking { read.clear(); SubtitleFit.vote(SubtitleFit.sort(subs.map { it.first }, disc), disc, { it.lang == "eng" }) { s -> read += s.id; subs.first { it.first == s }.second }?.id }
        val bad = sub("F.2000.BluRay-BAD") to lines(off = 7.0); val good = sub("F.2000.BluRay-GOOD") to lines(); val good2 = sub("F.2000.BluRay-GOOD2") to lines(off = 0.1)
        val fr = sub("F.2000.BluRay-FR", "fre") to lines(off = 0.05); val de = sub("F.2000.BluRay-DE", "ger") to lines(off = -0.1).filterIndexed { i, _ -> i % 5 != 0 }
        assertEquals("two against one", "F.2000.BluRay-GOOD", vote(bad, good, good2))
        assertEquals("others' languages count, too", "F.2000.BluRay-GOOD", vote(bad, good, fr, de))
        assertEquals("alone, it's the one", "F.2000.BluRay-BAD", vote(bad))
        assertEquals("one that drifts", "F.2000.BluRay-GOOD", vote(sub("F.2000.BluRay-PAL") to lines(speed = 23.976 / 25), good, fr))
        // Three made for DVD agree with each other, but not with what's on.
        val dvd = (1..3).map { sub("F.2000.DVDRip-D$it") to lines(seed = 9) }
        assertEquals("F.2000.BluRay-GOOD", vote(*dvd.toTypedArray(), good))
        assertEquals("one with a wrong name that fits the BluRays in other languages", "F.2000.DVDRip-X", vote(bad, sub("F.2000.DVDRip-X") to lines(), fr, de, sub("F.2000.BluRay-IT", "ita") to lines()))
        assertEquals("not one that can't be read", "F.2000.BluRay-GOOD", vote(sub("F.2000.BluRay-A") to null, good))
        assertNull(vote(sub("F.2000.BluRay-A") to null)); assertNull(vote(fr))
        assertEquals("a short one, when it's all there is", "F.2000.BluRay-S", vote(sub("F.2000.BluRay-S") to lines(n = 5), fr))
        // Only a handful are read, however many there are.
        vote(*(1..30).map { sub("F.2000.BluRay-N$it") to lines() }.toTypedArray(), *(1..30).map { sub("F.2000.BluRay-O$it", "l$it") to lines() }.toTypedArray())
        assertEquals(8, read.distinct().size)
        // Two camps, and one in another language that's known to be made for this file.
        val other = (1..2).map { sub("F.2000.BluRay-O$it", id = "O$it") to lines(off = 9.0) }
        assertEquals("O1", vote(other[0], other[1], good))
        val known = SubtitleFit.vote(listOf(fr.first, other[0].first, other[1].first, good.first), disc.copy(exact = setOf(fr.first.url)), { it.lang == "eng" }) { s -> (other + good + fr).first { it.first == s }.second }
        assertEquals("F.2000.BluRay-GOOD", known!!.id)
        val exact = sub("whatever", id = "exact")
        assertEquals("exact", SubtitleFit.vote(listOf(good.first, exact), disc.copy(exact = setOf(exact.url)), { true }) { lines(off = 3.0) }!!.id)
    }

    @Test fun whatTheyreCalled() {
        app.kinostash.android.Core.init(TestPlatform("fit")); app.kinostash.android.downloads.OfflineDownloads.init()
        val choices = SubtitleChoices()
        fun on(s: StreamItem) = choices.copyIs(PlayRequest(s, "Film", "movie", "tt1", "tt1", "Film", null, null))
        val own = SubtitleItem("own", "https://x/own.vtt", "eng")
        val subs = listOf(sub("Film.2000.1080p.BluRay.x264-GRP"), sub("Film.2000.DVDRip.XviD-aXXo"), sub("Film.2000.720p.WEB-DL-NTb"), sub(null, id = "a"), sub(null, id = "b"), sub("Film.2000.HDTV", "fre"))
        on(copy("Film.2000.2160p.BluRay.x265-GRP.mkv").copy(url = "https://x/f", infoHash = null, subtitles = listOf(own)))
        assertEquals(listOf(own), choices.all.value)
        assertEquals(listOf("English · made for this file", "English · made for this release", "English · DVD aXXo", "English · WEB NTb", "English · addon", "English · addon (2)", "French · TV"), choices.names(listOf(own) + subs))
        assertEquals(listOf("English · made for this release (SDH)", "English · DVD EDRP CD1"), choices.names(listOf(sub("Film.2000.BluRay-GRP").copy(file = "Film.2000.BluRay-GRP.HI.srt"), sub("Film.2000.DVDRip.CD1-EDRP"))))
        choices.all.value = listOf(own) + subs
        on(copy("Film.2000.DVDRip.XviD-aXXo.avi"))
        assertEquals("its own ones go with the copy", listOf(subs[1], subs[3], subs[4], subs[0], subs[2], subs[5]), choices.all.value)
        assertEquals(listOf("English · made for this release", "English · BluRay GRP"), choices.names(listOf(subs[1], subs[0])))
    }
}
