package app.kinostash.desktop

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamAggregator
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.SourceFallback
import app.kinostash.android.ui.SettingsIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one quality ladder (VideoQuality) and everything that's built from it. */
class VideoQualityTest {
    private fun named(name: String, description: String = "x") = StreamItem("A", name, description, "h$name", 0, null, emptyList(), null)
    private fun s(hash: String, q: String?, seeds: Int?) =
        StreamItem("A", q ?: "Unknown", listOfNotNull(seeds?.let { "👤 $it" }, "💾 1 GB").joinToString(" "), hash, 0, null, emptyList(), null)

    @Test fun ladderIsBestFirst() {
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "480p"), VideoQuality.KEYS)
        assertEquals(listOf("4K", "1440p", "1080p", "720p", "480p"), VideoQuality.entries.map { it.label })
        assertEquals("4K (2160p)", VideoQuality.P2160.settingLabel)
        assertEquals("1080p", VideoQuality.P1080.settingLabel)
    }

    @Test fun keysAndAliasesInAnyCase() {
        assertEquals(VideoQuality.P2160, VideoQuality.of("2160P"))
        assertEquals(VideoQuality.P2160, VideoQuality.of("4K"))
        assertEquals(VideoQuality.P2160, VideoQuality.of("uhd"))
        assertEquals(VideoQuality.P1440, VideoQuality.of("2K"))
        assertEquals(VideoQuality.P1440, VideoQuality.of("QHD"))
        assertEquals(VideoQuality.P1080, VideoQuality.of(" 1080p "))
        assertNull(VideoQuality.of("360p"))
        assertNull(VideoQuality.of(""))
        assertNull(VideoQuality.of(null))
    }

    @Test fun labels() {
        assertEquals("4K", VideoQuality.label("2160p"))
        assertEquals("4K", VideoQuality.label("4k"))
        assertEquals("1440p", VideoQuality.label("QHD"))
        assertEquals("1080p", VideoQuality.label("1080P"))
        assertNull(VideoQuality.label(null))
        assertNull(VideoQuality.label("Torrentio"))
    }

    @Test fun readsReleaseNames() {
        assertEquals("2160p", named("Torrentio\n4k HDR").quality)
        assertEquals("2160p", named("Torrentio", "The.Shawshank.Redemption.1994.2160p.BluRay.REMUX").quality)
        assertEquals("1440p", named("Movie 1440p WEB").quality)
        assertEquals("1440p", named("Movie 2K HDR").quality)
        assertEquals("2160p", named("Movie UHD BluRay").quality)
        assertEquals("720p", named("Show S01E01 720p").quality)
        assertNull(named("Movie DVDRip").quality)
    }

    @Test fun underscoresSeparateWordsLikeDots() {
        // Before: \b treated "_" as part of a word, so these had no quality at all.
        assertEquals("2160p", named("Movie_2019_2160p_HDR").quality)
        assertEquals("1080p", named("movie_1080p_x264").quality)
    }

    @Test fun onlyWholeTokens() {
        assertNull(named("Y2K 1999 DVDRip").quality)
        assertNull(named("x2160p0 4kb").quality)
        assertNull(VideoQuality.parse("UHDTV"))
    }

    @Test fun pixelHeightBeatsAnAlias() {
        // A 1080p encode of a UHD disc, and a 2K remaster released in 1080p.
        assertEquals(VideoQuality.P1080, VideoQuality.parse("Movie.2019.1080p.UHD.BluRay.x264"))
        assertEquals(VideoQuality.P1080, VideoQuality.parse("Film (2K Remaster) 1080p"))
        assertEquals(VideoQuality.P1440, VideoQuality.parse("Film (2K Remaster) WEB"))
        assertNull(VideoQuality.parse(null))
        assertNull(VideoQuality.parse(""))
    }

    @Test fun rankPutsUnknownLast() {
        assertEquals(0, VideoQuality.rank("4K"))
        assertEquals(4, VideoQuality.rank("480p"))
        assertEquals(VideoQuality.entries.size, VideoQuality.rank(null))
        assertEquals(VideoQuality.entries.size, VideoQuality.rank("360p"))
        assertEquals(listOf("2160p", "1080p", "480p", null), listOf(null, "480p", "2160p", "1080p").sortedWith(VideoQuality.BEST_FIRST))
    }

    @Test fun everyResolutionHasASettingWithTheSavedNamesUnchanged() {
        // These names are what's saved in settings and backups: they must never change.
        assertEquals(listOf("BEST", "HIGHEST", "Q2160", "Q1440", "Q1080", "Q720", "Q480"), QualityPref.entries.map { it.name })
        assertEquals(listOf("Most peers (fastest)", "Highest quality", "4K (2160p)", "1440p", "1080p", "720p", "480p"), QualityPref.entries.map { it.label })
        VideoQuality.entries.forEach { q ->
            assertEquals(q, QualityPref.of(q).target)
            assertTrue(QualityPref.of(q) in QualityPref.entries)
        }
        QualityPref.entries.forEach { assertTrue(QualityPref.valueOf(it.name) === it) }
        assertNull(QualityPref.BEST.target)
        assertNull(QualityPref.HIGHEST.target)
        assertTrue(runCatching { QualityPref.valueOf("Q999") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun fallbackLadderForEverySetting() {
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "480p", null), StreamPicker.qualityOrder(QualityPref.BEST))
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "480p", null), StreamPicker.qualityOrder(QualityPref.HIGHEST))
        assertEquals(listOf("2160p", "1440p", "1080p", "720p", "480p", null), StreamPicker.qualityOrder(QualityPref.of(VideoQuality.P2160)))
        assertEquals(listOf("1080p", "720p", "480p", "1440p", "2160p", null), StreamPicker.qualityOrder(QualityPref.of(VideoQuality.P1080)))
        assertEquals(listOf("480p", "720p", "1080p", "1440p", "2160p", null), StreamPicker.qualityOrder(QualityPref.of(VideoQuality.P480)))
        // Every ladder tries each resolution exactly once, then unknown.
        QualityPref.entries.forEach { p ->
            val l = StreamPicker.ladder(p)
            assertEquals(VideoQuality.entries.toSet(), l.filterNotNull().toSet())
            assertEquals(VideoQuality.entries.size + 1, l.size)
            assertNull(l.last())
        }
    }

    @Test fun pickPrefersQualityThenPeers() {
        val list = listOf(s("a", "1080p", 400), s("b", "720p", 900), s("c", "2160p", 80), s("d", null, 5000))
        assertEquals("d", StreamPicker.pick(list, QualityPref.BEST)?.infoHash)
        assertEquals("c", StreamPicker.pick(list, QualityPref.HIGHEST)?.infoHash)
        assertEquals("a", StreamPicker.pick(list, QualityPref.of(VideoQuality.P1080))?.infoHash)
        assertEquals("a", StreamPicker.pick(list, QualityPref.of(VideoQuality.P1440))?.infoHash) // no 1440p: next lower
        // Only streams of unknown quality: still something to play.
        assertEquals("d", StreamPicker.pick(listOf(s("d", null, 5)), QualityPref.of(VideoQuality.P720))?.infoHash)
        assertNull(StreamPicker.pick(emptyList(), QualityPref.HIGHEST))
    }

    @Test fun tiesInPeersGoToTheHigherQuality() {
        val list = listOf(s("a", "720p", 100), s("b", "2160p", 100), s("c", "1080p", 100))
        assertEquals("b", StreamPicker.pick(list, QualityPref.BEST)?.infoHash)
    }

    @Test fun listsSortByQualityThenSeeders() {
        val list = listOf(s("a", null, 999), s("b", "720p", 50), s("c", "2160p", 10), s("d", "720p", 300), s("e", "1440p", 1))
        assertEquals(listOf("c", "e", "d", "b", "a"), list.sortedWith(StreamPicker.LIST_ORDER).map { it.infoHash })
        assertEquals(listOf("c", "e", "d", "b", "a"), StreamAggregator.aggregate(list, hideJunk = false).map { it.infoHash })
    }

    @Test fun peopleSeeTheSameNamesEverywhere() {
        assertEquals("Switched to another copy (4K · 214 seeders)", SourceFallback.switchedNote(s("a", "2160p", 214)))
        assertTrue(SettingsIndex.search("qhd").any { it.label == "Preferred quality" })
        assertTrue(SettingsIndex.search("480p").any { it.label == "Preferred quality" })
    }
}
