package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.player.SkipTimes
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in (KS_LIVE=1, real network): AniSkip lookups through IMDb and Kitsu ids, including a split season. */
class SkipTimesLiveCheck {
    @Test fun lookups() {
        assumeTrue(System.getenv("KS_LIVE") != null)
        Core.init(TestPlatform("skiplive"))
        runBlocking {
            for ((id, len) in listOf("tt2560140:1:1" to 1_540_000L, "kitsu:7442:1" to 1_540_000L, "tt2560140:3:13" to 0L, "tt0903747:1:1" to 0L)) {
                println("SKIP $id -> ${SkipTimes.forEpisode(id, len)}")
            }
        }
    }
}
