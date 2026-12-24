package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.OtherNumbers
import app.kinostash.android.data.TitleFinder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in (KS_LIVE=1, real network): which of Kitsu's shows Chinese (and a few Japanese) shows are, and how many more copies that brings. */
class OtherNumbersLiveCheck {
    @Test fun shows() {
        assumeTrue(System.getenv("KS_LIVE") != null)
        Core.init(TestPlatform("numberslive"))
        TitleFinder.animeAddon = AddonClient.parseManifest("https://anime-kitsu.strem.fun/manifest.json", org.json.JSONObject("""{"id":"k","name":"Anime Kitsu","resources":["meta"],"types":["anime","movie","series"],"idPrefixes":["kitsu"]}"""))
        val shows = listOf(
            "tt15788086", "tt15816496", "tt20864534", "tt17048374", "tt31051492", "tt27507826", "tt20835030", "tt8810398", "tt27497198", "tt35064018", "tt28467848", "tt19902148", "tt28022382", "tt27162349",
            "tt27497430", "tt32766003", "tt12879782", "tt27517921", "tt14986786", "tt27432264", "tt2560140", "tt0388629", "tt10384610", "tt0903747", "tt8948436",
        )
        runBlocking {
            for (a in listOf("https://v3-cinemeta.strem.io/manifest.json", "https://torrentio.strem.fun/manifest.json")) Core.addons.install(a)
            app.kinostash.android.data.AnimeIds.ensure()
            val numbers = OtherNumbers(null, this) { t, i -> Core.addons.meta(t, i) }
            val torrentio = Core.addons.addons.value.first { it.name.startsWith("Torrentio") }
            for (some in shows.chunked(9)) some.map { tt ->
                async {
                    val m = Core.addons.meta("series", tt) ?: return@async "$tt ?"
                    val order = m.videos.filter { (it.season ?: 0) > 0 }
                    val at = System.currentTimeMillis()
                    val parts = runCatching { numbers.find(m) }
                    val ms = System.currentTimeMillis() - at
                    val some3 = listOf(0, order.size / 2, order.size * 4 / 5).distinct().map { order[it].id }
                    val copies = some3.map { id ->
                        val by = runCatching { AddonClient.streams(torrentio, "series", id).size }.getOrDefault(-1); val b = System.currentTimeMillis()
                        "$id ${numbers.of("series", id)} $by->${Core.addons.streamsFlow("series", id).last().items.size} (${System.currentTimeMillis() - b} ms)"
                    }
                    "$tt ${m.name} ${m.countries} ${order.size} eps, $ms ms: ${parts.getOrElse { listOf(it.toString()) }.joinToString { p -> (p as? OtherNumbers.Part)?.let { "${it.at}=${it.show}:${it.first}+${it.count}" } ?: "$p" }.take(420)}\n      ${copies.joinToString("; ")}"
                }
            }.awaitAll().forEach { println("RESULT $it") }
        }
    }
}
