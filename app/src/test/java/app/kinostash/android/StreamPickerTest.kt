package app.kinostash.android

import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamPickerTest {
    private fun s(q: String, seeds: Int) = StreamItem("Torrentio", q, "👤 $seeds 💾 1 GB", "h$q$seeds", 0, null, emptyList(), null)

    private val streams = listOf(s("1080p", 50), s("1080p", 400), s("720p", 900), s("2160p", 12), s("2160p", 80))

    @Test fun mostPeersPicksBestSeededStreamOfAnyQuality() {
        assertEquals("h720p900", StreamPicker.pick(streams, QualityPref.BEST)?.infoHash)
        assertEquals("h720p900", StreamPicker.pick(streams, QualityPref.BEST, forDownload = true)?.infoHash)
    }

    @Test fun highestQualityPicksTopResolutionWithMostSeeders() {
        assertEquals("h2160p80", StreamPicker.pick(streams, QualityPref.HIGHEST)?.infoHash)
    }

    @Test fun preferredQualityWithMostSeeders() {
        assertEquals("h1080p400", StreamPicker.pick(streams, QualityPref.of(VideoQuality.P1080))?.infoHash)
    }

    @Test fun fallsBackToNextLowerQuality() {
        val no720 = streams.filterNot { it.quality == "720p" } + s("480p", 30)
        assertEquals("h480p30", StreamPicker.pick(no720, QualityPref.of(VideoQuality.P720))?.infoHash)
    }

    @Test fun fallsBackToHigherWhenNothingLower() {
        val only4k = listOf(s("2160p", 5), s("2160p", 9))
        assertEquals("h2160p9", StreamPicker.pick(only4k, QualityPref.of(VideoQuality.P480))?.infoHash)
    }

    @Test fun barelySharedPreferredQualityGivesWayToAWellSharedOne() {
        val thin1080 = listOf(s("1080p", 2), s("720p", 300), s("480p", 40))
        assertEquals("h720p300", StreamPicker.pick(thin1080, QualityPref.of(VideoQuality.P1080))?.infoHash)
        // The next quality isn't much better shared either: keep the preferred one.
        val allThin = listOf(s("1080p", 2), s("720p", 8))
        assertEquals("h1080p2", StreamPicker.pick(allThin, QualityPref.of(VideoQuality.P1080))?.infoHash)
        // Five or more seeders is enough to keep the preferred quality.
        assertEquals("h1080p5", StreamPicker.pick(listOf(s("1080p", 5), s("720p", 900)), QualityPref.of(VideoQuality.P1080))?.infoHash)
    }

    @Test fun orderIsPreferredThenLowerThenHigher() {
        assertEquals(listOf("1080p", "720p", "480p", "1440p", "2160p", null), StreamPicker.qualityOrder(QualityPref.of(VideoQuality.P1080)))
    }

    private fun sized(q: String, seeds: Int, size: String) = StreamItem("Torrentio", q, "👤 $seeds 💾 $size", "h$q$size", 0, null, emptyList(), null)

    @Test fun downloadsKeepUnderTheSizeLimit() {
        val list = listOf(sized("2160p", 300, "58.2 GB"), sized("2160p", 90, "14.1 GB"), sized("1080p", 400, "2,3 GB"), sized("1080p", 20, "9.8 GB"))
        val tenGb = 10L shl 30
        assertEquals("h2160p14.1 GB", StreamPicker.pick(list, QualityPref.HIGHEST, forDownload = true, maxBytes = 15L shl 30)?.infoHash)
        assertEquals("h1080p2,3 GB", StreamPicker.pick(list, QualityPref.HIGHEST, forDownload = true, maxBytes = tenGb)?.infoHash)
        // Streaming ignores the limit.
        assertEquals("h2160p58.2 GB", StreamPicker.pick(list, QualityPref.HIGHEST, maxBytes = tenGb)?.infoHash)
        // Nothing fits: the smallest.
        assertEquals("h1080p2,3 GB", StreamPicker.pick(list, QualityPref.HIGHEST, forDownload = true, maxBytes = 1L shl 30)?.infoHash)
    }

    @Test fun sizesParse() {
        assertEquals(1717986918L, sized("1080p", 1, "1.6 GB").sizeBytes)
        assertEquals(700L shl 20, StreamItem("A", "720p", "Movie 700 MB rip", "x", 0, null, emptyList(), null).sizeBytes)
        assertEquals(null, StreamItem("A", "720p", "no size here", "x", 0, null, emptyList(), null).sizeBytes)
    }

    @Test fun oneCopyForEachQualityToChangeToWhileWatching() {
        fun List<StreamItem>.ids() = map { it.infoHash ?: it.url }
        val unknown = StreamItem("Torrentio", "Film", "👤 5000", "unknown", 0, null, emptyList(), null)
        assertEquals("the best shared, best quality first", listOf("h2160p80", "h1080p400", "h720p900"), StreamPicker.perQuality(streams + unknown).ids())
        val debrid = StreamItem("Debrid", "720p", "", null, null, "http://x/720p.mkv", emptyList(), null)
        assertEquals("a direct link starts at once", "http://x/720p.mkv", StreamPicker.perQuality(streams + debrid).ids().last())
        val mine = s("1080p", 1).copy(addonName = app.kinostash.android.data.OwnLinks.NAME)
        assertEquals("yours, from a link you opened", "h1080p1", StreamPicker.perQuality(streams + mine).ids()[1])
        // What's on stands for its quality: not the best shared one, or not even listed any more.
        assertEquals(listOf("h2160p80", "h1080p50", "h720p900"), StreamPicker.perQuality(streams, playing = s("1080p", 50)).ids())
        assertEquals("h480p1", StreamPicker.perQuality(streams, playing = s("480p", 1)).ids().last())
        // Unless it doesn't play.
        assertEquals("h1080p50", StreamPicker.perQuality(streams, playing = s("1080p", 400), broken = true).ids()[1])
        assertEquals(3, StreamPicker.perQuality(streams, playing = s("480p", 1), broken = true).size)
    }

    @Test fun whatACopyIsLikeInAFewWords() {
        assertEquals("1 GB · fast", app.kinostash.android.data.StreamLabels.brief(s("2160p", 400)))
        assertEquals("1 GB · few sources", app.kinostash.android.data.StreamLabels.brief(s("2160p", 2)))
        assertEquals("Debrid", app.kinostash.android.data.StreamLabels.brief(StreamItem("Debrid", "720p", "", null, null, "http://x/720p.mkv", emptyList(), null)))
    }
}
