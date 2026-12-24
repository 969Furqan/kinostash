package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.OtherNumbers
import app.kinostash.android.data.OtherNumbers.Part
import app.kinostash.android.data.TitleFinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** What an anime's episode is called in the other numbering (IMDb's, Kitsu's), and the copies and subtitles that brings. The shows and days are real ones. */
class OtherNumbersTest {
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "series/top")
    private val both = addons.addon("Both", """{"resources":[{"name":"stream","types":["movie","series"],"idPrefixes":["tt","kitsu"]}],"catalogs":[]}""")
    private val anime = addons.addon("OnlyAnime", """{"resources":[{"name":"stream","types":["series"],"idPrefixes":["kitsu:"]}],"catalogs":[]}""")
    private val subs = addons.addon("Subs", """{"resources":[{"name":"subtitles","types":["movie","series"],"idPrefixes":["tt"]}],"catalogs":[]}""")
    private val kitsu = addons.addon("Kitsu", """{"resources":[{"name":"meta","types":["series","movie"],"idPrefixes":["kitsu"]}],"catalogs":[]}""")
    private val platform = TestPlatform("numbers")

    @Before fun setUp() {
        Core.init(platform)
        addons.install()
        Core.addons.remove(Core.addons.addons.value.first { it.name == "Kitsu" })
        TitleFinder.animeAddon = AddonClient.parseManifest(kitsu.url, kitsu.manifest)
    }
    @After fun tearDown() = addons.close()

    /** [count] episodes from [day] on, a week apart (or all on that day, as Kitsu has them mostly). */
    private fun videos(count: Int, day: String, weekly: Boolean = true, id: (Int) -> String, more: JSONObject.(Int) -> Unit = {}) = (1..count).map { n ->
        JSONObject().put("id", id(n)).put("title", "Episode $n").put("episode", n).put("released", "${LocalDate.parse(day).plusDays(if (weekly) 7L * (n - 1) else 0)}T00:00:00.000Z").apply { more(n) }
    }

    private fun imdb(tt: String, name: String, vararg seasons: Pair<Int, String>, country: String = "China", genre: String = "Animation") = cine.answer("/meta/series/$tt.json", JSONObject().put("meta", JSONObject()
        .put("id", tt).put("type", "series").put("name", name).put("country", country).put("genres", JSONArray(listOf(genre)))
        .put("videos", JSONArray(seasons.flatMapIndexed { s, (count, day) -> videos(count, day, id = { "$tt:${s + 1}:$it" }) { put("season", s + 1) } }))).toString())

    private class K(val id: Int, val name: String, val also: String, val count: Int, val day: String, val type: String = "ONA", val told: String? = null)

    /** Kitsu has these [shows], and they're what it finds for each of the [words]. */
    private fun kitsu(vararg words: String, shows: List<K>) {
        for (w in words) kitsu.answer("/catalog/anime/kitsu-anime-list/search=$w.json", JSONObject().put("metas", JSONArray(shows.map { k ->
            JSONObject().put("id", "kitsu:${k.id}").put("type", if (k.type == "MOVIE") "movie" else "series").put("animeType", k.type).put("name", k.name).put("aliases", JSONArray(listOf(k.also))).put("releaseInfo", k.day.take(4))
        })).toString())
        for (k in shows) kitsu.answer("/meta/series/kitsu:${k.id}.json", JSONObject().put("meta", JSONObject().put("id", "kitsu:${k.id}").put("type", "series").put("name", k.name)
            .put("videos", JSONArray(videos(k.count, k.day, weekly = false, id = { "kitsu:${k.id}:$it" }) { n -> put("season", 1); k.told?.split(':')?.let { (tt, s, first) -> put("imdb_id", tt).put("imdbSeason", s.toInt()).put("imdbEpisode", first.toInt() + n - 1) } }))).toString())
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun numbers(file: File? = null) = OtherNumbers(file, scope) { t, i -> Core.addons.meta(t, i) }
    private fun find(tt: String): List<Part> = runBlocking { numbers().find(Core.addons.meta("series", tt)!!) }

    private fun throneOfSeal() {
        imdb("tt19902148", "Throne of Seal", 208 to "2022-04-28")
        kitsu("Throne of Seal", shows = listOf(
            K(46093, "Shen Yin Wangzuo", "Throne of Seal", 26, "2022-04-28"), K(46552, "Shen Yin Wangzuo 2", "Throne of Seal 2", 130, "2022-10-27"),
            K(50289, "Shen Yin Wangzuo 3", "Throne of Seal 3", 52, "2025-04-24"), K(47000, "Shen Yin Wangzuo Movie", "Throne of Seal Movie", 1, "2022-04-28", "MOVIE"),
        ))
    }

    @Test fun oneSeasonHereIsThreeShowsThere() {
        throneOfSeal()
        assertEquals(listOf(Part("1:1", "kitsu:46093", 1, 26), Part("1:27", "kitsu:46552", 1, 130), Part("1:157", "kitsu:50289", 1, 52)), find("tt19902148"))
    }

    @Test fun seasonsGoByTheirFirstDay() {
        // Kitsu lacks the fifth, and calls the sixth something else. What came out the same day but is much shorter is an extra.
        imdb("tt20835030", "Immortality", 12 to "2022-01-29", 12 to "2023-07-08", 16 to "2024-04-19", 16 to "2024-08-26", 26 to "2025-12-20")
        kitsu("Immortality", shows = listOf(
            K(45999, "Yong Sheng: Fanwai", "Immortality Extra", 2, "2022-01-29"), K(45953, "Yong Sheng", "Immortality", 12, "2022-01-28"), K(47652, "Yong Sheng: Shi Nian Zhi Yue", "Immortality 2", 12, "2023-07-08"),
            K(48811, "Yong Sheng: Qizhuang Shanhe", "", 16, "2024-04-19"), K(50458, "Yong Sheng: Tai Yuan Xian Fu", "", 12, "2025-12-20"), K(43274, "Fanren Xiu Xian Chuan", "A Record of a Mortal's Journey to Immortality", 12, "2024-05-10"),
        ))
        assertEquals(listOf(Part("1:1", "kitsu:45953", 1, 12), Part("2:1", "kitsu:47652", 1, 12), Part("3:1", "kitsu:48811", 1, 16), Part("5:1", "kitsu:50458", 1, 12)), find("tt20835030"))
    }

    @Test fun itMayGoOnIntoTheNextSeason() {
        // "A Mortal's Journey": the sixth and seventh season are one there. The third there is a few more than the season has here: that says nothing about the next.
        imdb("tt12879782", "A Mortal's Journey", 17 to "2020-07-25", 28 to "2025-01-18", 24 to "2025-08-02", 10 to "2026-06-13", 10 to "2027-01-16")
        kitsu("A Mortal's Journey", shows = listOf(
            K(43274, "Fanren Xiu Xian Chuan", "A Record of a Mortal's Journey to Immortality", 8, "2020-07-25"), K(43794, "Fanren Xiu Xian Chuan Zhi Fanren Feng Qi", "", 9, "2020-09-19"),
            K(49511, "Fanren Xiu Xian Zhuan 4th Season", "", 52, "2025-01-18"), K(50789, "Fanren Xiu Xian Chuan 5", "", 12, "2026-06-13"),
        ))
        assertEquals(listOf(Part("1:1", "kitsu:43274", 1, 8), Part("1:9", "kitsu:43794", 1, 9), Part("2:1", "kitsu:49511", 1, 52), Part("4:1", "kitsu:50789", 1, 10)), find("tt12879782"))
    }

    @Test fun anotherShowOfThatNameIsAnother() {
        // The one with actors: its days are others.
        imdb("tt28467848", "White Cat Legend", 36 to "2024-02-20", genre = "Drama")
        imdb("tt284678480", "White Cat Legend", 36 to "2024-02-20")
        kitsu("White Cat Legend", shows = listOf(K(43165, "Da Li Si Ri Zhi", "White Cat Legend", 12, "2020-04-10"), K(51158, "Da Li Si Rizhi 3rd Season", "White Cat Legend 3", 16, "2024-10-15")))
        assertEquals(emptyList<Part>(), find("tt284678480"))
        // Not drawn at all: nobody is asked.
        val asked = kitsu.asked.size
        runBlocking { assertNull(numbers().of("series", "tt28467848:1:1")) }
        assertEquals(asked, kitsu.asked.size)
        // "The Dragon Prince" is two shows, both weekly: that one of them began on a day the other had an episode is no wonder.
        imdb("tt27507826", "The Dragon Prince", 26 to "2024-05-30")
        kitsu("The Dragon Prince", shows = listOf(K(48220, "The Dragon Prince Season 6", "", 9, "2024-07-25"), K(48950, "Yuan Zun", "Dragon Prince Yuan", 26, "2024-05-30"), K(49001, "Tsuki ga Michibiku", "", 12, "2024-05-30")))
        assertEquals(listOf(Part("1:1", "kitsu:48950", 1, 26)), find("tt27507826"))
    }

    @Test fun whatKitsuSaysItselfGoesFirst() {
        imdb("tt2560140", "Attack on Titan", 25 to "2013-04-07", 12 to "2017-04-01", 22 to "2018-07-23", country = "Japan")
        imdb("tt10384610", "Scissor Seven", 10 to "2018-04-25", 10 to "2019-10-23")
        kitsu("Attack on Titan", shows = listOf(
            K(8671, "Shingeki no Kyojin Season 2", "", 12, "2017-01-01", "TV", "tt2560140:2:1"), K(7442, "Shingeki no Kyojin", "", 25, "2013-01-01", "TV", "tt2560140:1:1"),
            K(13569, "Shingeki no Kyojin Season 3", "", 12, "2018-01-01", "TV", "tt2560140:3:1"), K(41982, "Shingeki no Kyojin Season 3 Part 2", "", 10, "2019-01-01", "TV", "tt2560140:3:13"),
        ))
        assertEquals(listOf(Part("1:1", "kitsu:7442", 1, 25), Part("2:1", "kitsu:8671", 1, 12), Part("3:1", "kitsu:13569", 1, 12)), find("tt2560140").take(3))
        // The numbers of an older title: the day tells.
        kitsu("Scissor Seven", shows = listOf(K(42503, "Cike Wu Liuqi", "Scissor Seven", 10, "2018-04-25", told = "tt11503082:1:1"), K(42969, "Wu Liuqi Zhi Zui Qiang", "Scissor Seven Season 2", 10, "2019-10-23", told = "tt11503082:2:1")))
        assertEquals(listOf(Part("1:1", "kitsu:42503", 1, 10), Part("2:1", "kitsu:42969", 1, 10)), find("tt10384610"))
    }

    @Test fun itsLookedUpOnce() = runBlocking {
        throneOfSeal()
        val file = File(platform.filesDir, "numbers-once.txt").apply { delete() }
        val first = numbers(file)
        assertEquals("kitsu:46552:79", first.of("series", "tt19902148:1:105")); assertEquals("kitsu:46093:1", first.of("series", "tt19902148:1:1"))
        assertNull("specials are nobody's", first.of("series", "tt19902148:0:1")); assertNull(first.of("series", "tt19902148:1:209"))
        val asked = kitsu.asked.size
        // After closing the app, too.
        val again = numbers(file)
        assertEquals("kitsu:50289:1", again.of("series", "tt19902148:1:157")); assertEquals("kitsu:50289:52", again.of("series", "tt19902148:1:208"))
        assertEquals(asked, kitsu.asked.size)
        // One that wasn't found isn't looked for each time, but in a few days (a new season may be there by then).
        imdb("tt77", "Nobody Knows It", 12 to "2024-01-01"); kitsu("Nobody Knows It", shows = emptyList())
        assertNull(again.of("series", "tt77:1:1")); val now = kitsu.asked.size
        assertNull(again.of("series", "tt77:1:2")); assertNull(numbers(file).of("series", "tt77:1:3")); assertEquals(now, kitsu.asked.size)
        val today = System.currentTimeMillis() / 86_400_000
        file.writeText("tt19902148 $today 1:1=kitsu:46093:1+26\n")
        assertNull(numbers(file).of("series", "tt19902148:1:27"))
        file.writeText("tt19902148 ${today - 5} 1:1=kitsu:46093:1+26\n")
        assertEquals("kitsu:46552:1", numbers(file).of("series", "tt19902148:1:27"))
        // What can't be read any more is as good as nothing.
        file.writeText("gibberish and more\n")
        assertEquals("kitsu:46552:1", numbers(file).of("series", "tt19902148:1:27"))
        // No answer isn't an answer.
        kitsu.down = true
        imdb("tt78", "Out Of Reach", 12 to "2024-01-01")
        assertNull(numbers(file).of("series", "tt78:1:1"))
        assertFalse("tt78" in file.readText())
    }

    @Test fun andBackAgain() = runBlocking {
        val numbers = numbers()
        kitsu("x", shows = listOf(K(42037, "Douluo Dalu 2", "Soul Land 2", 52, "2019-07-06", told = "tt8948436:1:27"), K(46093, "Shen Yin Wangzuo", "", 26, "2022-04-28")))
        assertEquals("tt8948436:1:78", numbers.of("series", "kitsu:42037:52"))
        assertNull("beyond its last", numbers.of("series", "kitsu:42037:53")); assertNull("nobody says", numbers.of("series", "kitsu:46093:1"))
        kitsu.answer("/meta/movie/kitsu:7.json", """{"meta":{"id":"kitsu:7","type":"movie","name":"Jiang Ziya","imdb_id":"tt10370380"}}""")
        assertEquals("tt10370380", numbers.of("movie", "kitsu:7"))
        assertNull(numbers.of("movie", "tt10370380")); assertNull(numbers.of("series", "tmdb:1:2:3")); assertNull(OtherNumbers.kind("tmdb:1"))
    }

    @Test fun copiesByBothNumbers() = runBlocking {
        throneOfSeal()
        both.has("series", "tt19902148:1:1", "Throne of Seal 1080p" to 3)
        both.has("series", "kitsu:46093:1", "Shen yin wang zuo 001 1080p" to 12, "Throne of Seal 1080p" to 3, "Throne of Seal 4K" to 7)
        anime.has("series", "kitsu:46093:1", "Fansub 1080p" to 9)
        val p = Core.addons.streamsFlow("series", "tt19902148:1:1").last()
        assertEquals(listOf("Throne of Seal 4K", "Shen yin wang zuo 001 1080p", "Fansub 1080p", "Throne of Seal 1080p"), p.items.map { it.name })
        assertTrue(p.complete); assertEquals(emptyList<String>(), p.failed)
        // With enough by the first there's no need. The one that only goes by Kitsu's is asked all the same.
        both.has("series", "tt19902148:1:27", *(1..5).map { "Copy $it 1080p" to it }.toTypedArray()); anime.has("series", "kitsu:46552:1", "Fansub 1080p" to 9)
        assertEquals(6, Core.addons.streamsFlow("series", "tt19902148:1:27").last().items.size)
        assertFalse("/stream/series/kitsu:46552:1.json" in both.asked); assertTrue("/stream/series/kitsu:46552:1.json" in anime.asked)
    }

    @Test fun titlesOpenedByKitsusNumber() = runBlocking {
        kitsu("x", shows = listOf(K(42037, "Douluo Dalu 2", "Soul Land 2", 52, "2019-07-06", told = "tt8948436:1:27")))
        both.answer("/stream/series/kitsu:42037:2.json", """{"streams":[]}"""); both.has("series", "tt8948436:1:28", "Soul Land 28 1080p" to 20)
        anime.has("series", "kitsu:42037:2", "Fansub 1080p" to 9)
        assertEquals(listOf("Soul Land 28 1080p", "Fansub 1080p"), Core.addons.streamsFlow("series", "kitsu:42037:2").last().items.map { it.name })
        // Subtitles, which hardly any addon has by those numbers.
        subs.answer("/subtitles/series/tt8948436:1:28.json", """{"subtitles":[{"id":"1","url":"https://example.org/1.srt","lang":"eng"}]}""")
        assertEquals(listOf("https://example.org/1.srt"), Core.addons.subtitles("series", "kitsu:42037:2").map { it.url })
    }

    @Test fun thatItHasNoMoreIsNoFailure() = runBlocking {
        throneOfSeal()
        both.has("series", "tt19902148:1:1", "Throne of Seal 1080p" to 3)
        both.answer("/stream/series/kitsu:46093:1.json", "not json at all")
        anime.answer("/stream/series/kitsu:46093:1.json", """{"streams":[]}""")
        val p = Core.addons.streamsFlow("series", "tt19902148:1:1").last()
        assertEquals(1, p.items.size); assertEquals(emptyList<String>(), p.failed)
        // One that knows only the other number and is down is one that didn't answer.
        anime.down = true
        val q = Core.addons.streamsFlow("series", "tt19902148:1:2").last()
        assertEquals(listOf("OnlyAnime"), q.failed)
        anime.down = false; anime.has("series", "kitsu:46093:2", "Fansub 1080p" to 9)
        assertEquals(listOf("Fansub 1080p"), Core.addons.askMissing("series", "tt19902148:1:2", now = true)!!.items.map { it.name })
    }

    @Test fun namesThatMeanTheSame() {
        fun alike(a: String, vararg b: String) = OtherNumbers.alike(a, b.toList())
        assertTrue(alike("A Mortal's Journey", "Fanren Xiu Xian Chuan", "A Record of a Mortal’s Journey to Immortality")); assertTrue(alike("Stellar Transformation", "Stellar Transformations 2nd Season"))
        assertTrue(alike("Soul Land 2: The Peerless Tang Clan", "Soul Land 2: The Unrivaled Tang Sect")); assertFalse(alike("The Great Ruler", "Seija Musou: Salaryman"))
        assertFalse("nothing but numbers says nothing", alike("The 2nd Season", "Anything"))
        assertTrue(OtherNumbers.related("Xing Chen Bian", "Xingchen Bian: Xichen Yao Hai")); assertTrue(OtherNumbers.related("Fanren Xiu Xian Chuan", "Fanren Xiu Xian Zhuan: Chu Ru Xinghai"))
        assertFalse(OtherNumbers.related("Wanmei Shijie", "Wan Yu Zhi Wang")); assertFalse(OtherNumbers.related("Dragon Ball Z", "Dragon Prince Yuan"))
        assertTrue(OtherNumbers.related("Da Zhu Zai Nian Fan", "Da Zhu Zai (2023) 2nd Season")); assertTrue(OtherNumbers.related("Xian Ni", "Xian Ni 2nd Season")); assertFalse(OtherNumbers.related("2nd Season", "2nd Season"))
    }
}
