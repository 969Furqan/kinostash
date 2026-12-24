package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.VideoHash
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.SubtitleChoices
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.ui.HomeTabs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLEncoder

/** Asking the addons for subtitles, and keeping the ones that fit. */
class SubtitleChoicesTest {
    private val addons = FakeAddons()
    @Before fun setUp() { Core.init(TestPlatform("choices")); OfflineDownloads.init() }
    @After fun tearDown() = addons.close()

    private fun subs(name: String) = addons.addon(name, """{"resources":["subtitles"],"catalogs":[]}""")
    private val FakeAddons.FakeAddon.at get() = url.removeSuffix("/manifest.json")
    /** What it offers: name, language and the release it was made for (with "h": found by the fingerprint). */
    private fun FakeAddons.FakeAddon.offers(vararg subs: List<String>) = JSONObject().put("subtitles", JSONArray(subs.map { s ->
        JSONObject().put("id", s[0]).put("url", "$at/srt/${s[0]}").put("lang", s[1]).put("movieReleaseName", s[2]).put("m", s.getOrElse(3) { "i" })
    })).toString()
    /** A line every few seconds, all of them [late] ms late. */
    private fun srt(name: String, late: Int = 0) = (0 until 200).joinToString("\n\n") { n ->
        fun at(ms: Int) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        val ms = n * 4_000 + (n * 37 % 11) * 170 + late; "${n + 1}\n${at(ms)} --> ${at(ms + 1_000)}\n$name $n"
    }
    private fun copy(file: String, hash: String? = null) = StreamItem("A", "A 1080p", "", hash, 0, if (hash == null) "https://x/$file" else null, emptyList(), file)
    private fun request(id: String, s: StreamItem) = PlayRequest(s, "Film", "movie", id, id, "Film", null, null)

    @Test fun anAddonThatHangsDoesntKeepTheOthersFromYou() = runBlocking {
        val quick = subs("Quick"); val slow = subs("Slow")
        for (path in listOf("/subtitles/movie/tt8301/filename=a.mkv.json", "/subtitles/movie/tt8301.json")) {
            quick.answer(path, quick.offers(listOf("Q", "eng", "F.2000.BluRay-Q"))); slow.answer(path, slow.offers(listOf("S", "eng", "F.2000.BluRay-S")), afterMs = 60_000)
        }
        addons.install()
        val began = System.currentTimeMillis()
        assertEquals("the ones that are there in time", listOf("Q"), Core.addons.subtitles("movie", "tt8301", "filename=a.mkv", withinMs = 1_000).map { it.id })
        assertTrue(System.currentTimeMillis() - began < 5_000)
        val choices = SubtitleChoices(); val r = request("tt8301", copy("a.mkv")); choices.copyIs(r)
        val there = CompletableDeferred<List<String>>()
        val asking = launch(Dispatchers.IO) { choices.ask(r, null) { there.complete(choices.inLanguage("en").map { it.id }) } }
        assertEquals("without waiting for the other", listOf("Q"), withTimeout(5_000) { there.await() })
        asking.cancel()
    }

    /** What the addons say about the copy before says nothing about the one that's on now. */
    @Test fun madeForTheCopyThatsOn() = runBlocking {
        val film = File.createTempFile("film", ".mkv").apply { writeBytes(ByteArray(200_000) { (it * 31).toByte() }); deleteOnExit() }
        val i = VideoHash.ofFile(film)!!
        val a = subs("Prints")
        fun path(name: String) = "/subtitles/movie/tt8302/videoHash=${i.hash}&videoSize=${i.size}&filename=$name.json"
        val answer = a.offers(listOf("WEB", "eng", "F.2000.WEB-DL-WEBBER"), listOf("EXACT", "eng", "F.2000", "h"), listOf("DISC", "eng", "F.2000.BluRay-DDD"))
        a.answer(path("F.2000.BluRay-X.mkv"), answer, afterMs = 700)
        addons.install()
        val choices = SubtitleChoices()
        val first = request("tt8302", copy("F.2000.BluRay-X.mkv")); val second = request("tt8302", copy("F.2000.WEB-DL-Y.mkv"))
        choices.copyIs(first)
        choices.ask(first, film.path) {}
        assertEquals(listOf("EXACT", "DISC", "WEB"), choices.all.value.map { it.id })
        assertEquals(listOf("English · made for this file", "English · BluRay DDD", "English · WEB WEBBER"), choices.names(choices.all.value))
        choices.copyIs(second)
        assertEquals("sorted for the other one", listOf("WEB", "DISC", "EXACT"), choices.all.value.map { it.id })
        assertEquals("English · addon", choices.names(choices.all.value).last())
        // The answer about the first comes in when the second is on.
        val late = SubtitleChoices(); late.copyIs(first)
        val asking = async(Dispatchers.IO) { late.ask(first, film.path) {} }
        delay(300); late.copyIs(second); asking.await()
        assertEquals(listOf("WEB", "DISC", "EXACT"), late.all.value.map { it.id })
        assertTrue(late.names(late.all.value).none { "this file" in it })
    }

    @Test fun savedWithADownload() = runBlocking {
        val a = subs("Keeps"); val name = "Film.2020.1080p.BluRay.x264-XYZ.mkv"
        a.answer("/subtitles/movie/tt8303/filename=$name.json", a.offers(
            listOf("DVD", "eng", "Film.2020.DVDRip-A"), listOf("LATE", "eng", "Film.2020.BluRay-LATE"), listOf("GOOD", "eng", "Film.2020.BluRay-GOOD"), listOf("FR", "fre", "Film.2020.BluRay-FR"), listOf("DE", "ger", "Film.2020.BluRay-DE"),
        ))
        a.answer("/srt/DVD", srt("DVD", 11_500)); a.answer("/srt/LATE", srt("LATE", 2_200)); for (n in listOf("GOOD", "FR", "DE")) a.answer("/srt/$n", srt(n))
        addons.install()
        Core.settings.subtitleLanguage = "en"
        val item = OfflineDownloads.enqueue(copy(name, "ab".repeat(20)).copy(description = "Film 2020 1080p BluRay\n👤 5"), DownloadMeta("Film", null, "movie", "tt8303", "tt8303", "Film", null, null, null))!!
        try {
            assertEquals("Film 2020 1080p BluRay", item.about)
            assertEquals(item, app.kinostash.android.downloads.DownloadItem.fromJson(item.toJson()))
            // One an older version saved: whatever came first.
            val dir = File(OfflineDownloads.itemDir(item.id), "subs").apply { mkdirs() }
            File(dir, "en.1.srt").writeText(srt("DVD", 11_500))
            assertEquals(null, OfflineSubtitles.saved(item.id).single().release)
            assertEquals(2, OfflineSubtitles.fetch(item))
            val saved = OfflineSubtitles.saved(item.id)
            assertEquals(listOf("Film.2020.BluRay-GOOD", "Film.2020.BluRay-LATE"), saved.map { it.release })
            assertEquals("GOOD 0", SubtitleFiles.cues(saved[0])!!.first().text)
            assertEquals("nothing more to do", 0, OfflineSubtitles.fetch(item))
            val choices = SubtitleChoices()
            choices.copyIs(PlayRequest(null, "Film", "movie", "tt8303", "tt8303", "Film", null, null, filePath = "/x/$name", downloadId = item.id), saved)
            assertEquals(listOf("English · BluRay GOOD", "English · BluRay LATE"), choices.names(saved))
            // Its addons can't be reached: what's there stays.
            a.down = true
            assertEquals(0, OfflineSubtitles.fetch(item, replace = true))
            assertEquals(saved, OfflineSubtitles.saved(item.id))
        } finally { OfflineDownloads.store.remove(item.id) }
    }

    /** An .ass file is saved with a download as it was made, if there's more to it than words; one without comes as .srt, which more players read. */
    @Test fun animeSubtitlesAreSavedWithTheirLook() = runBlocking {
        val a = subs("Anime"); val name = "Anime.S01E01.1080p.WEB.mkv"
        a.answer("/subtitles/movie/tt8304/filename=$name.json", a.offers(listOf("LOOK", "eng", "Anime.1080p.WEB-ONE"), listOf("WORDS", "eng", "Anime.1080p.WEB-TWO")))
        fun ass(sign: String) = "[Script Info]\n[V4+ Styles]\nFormat: Name, Fontname\nStyle: Default,Arial\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            (0 until 60).joinToString("\n") { "Dialogue: 0,0:%02d:%02d.00,0:%02d:%02d.50,Default,,0,0,0,,$sign".format(it / 6, it % 6 * 10, it / 6, it % 6 * 10 + 2) + "Line $it" }
        a.answer("/srt/LOOK", ass("{\\pos(10,20)}")); a.answer("/srt/WORDS", ass(""))
        addons.install()
        Core.settings.subtitleLanguage = "en"
        val item = OfflineDownloads.enqueue(copy(name, "ac".repeat(20)).copy(description = "Anime 1080p WEB\n👤 5"), DownloadMeta("Anime", null, "movie", "tt8304", "tt8304", "Anime", null, null, null))!!
        try {
            assertEquals(2, OfflineSubtitles.fetch(item))
            val saved = OfflineSubtitles.saved(item.id)
            val files = saved.associate { it.release to it.url.substringAfterLast('.') }
            assertEquals(mapOf("Anime.1080p.WEB-ONE" to "ass", "Anime.1080p.WEB-TWO" to "srt"), files)
            val look = SubtitleFiles.file(saved.first { it.url.endsWith(".ass") })!!
            assertEquals(ass("{\\pos(10,20)}"), look.script)
            assertEquals("Line 0", look.lines.first().text)
            assertEquals(null, SubtitleFiles.file(saved.first { it.url.endsWith(".srt") })!!.script)
        } finally { OfflineDownloads.store.remove(item.id) }
    }

    @Test fun whatWasReadIsKeptButNotForEver() {
        val dir = File(System.getProperty("java.io.tmpdir"), "tidy-${System.nanoTime()}").apply { mkdirs() }
        fun files(n: Int) = repeat(n) { File(dir, "f$it").apply { writeText("x") }.setLastModified(1_000_000_000_000L + it * 1_000L) }
        files(470); SubtitleFiles.tidy(dir)
        assertEquals("a few more don't matter", 470, dir.list()!!.size)
        files(500); SubtitleFiles.tidy(dir)
        assertEquals((100 until 500).map { "f$it" }.toSet(), dir.list()!!.toSet())
        dir.deleteRecursively()
    }

    /** An addon that lists a genre twice, or one without a name: each is a chip once (two of the same would close the app). */
    @Test fun aGenreListedTwice() {
        addons.addon("Twice", """{"resources":["catalog"],"catalogs":[{"type":"movie","id":"top","name":"Top","extra":[{"name":"genre","options":["Action","","Drama","Action"," "]}]}]}""")
        addons.install()
        val c = Core.addons.addons.value.single { it.name == "Twice" }.catalogs.single()
        assertEquals(listOf("Action", "Drama"), HomeTabs.visibleGenres(c))
    }
}
