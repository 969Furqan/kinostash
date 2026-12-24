package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.FakeAddons
import app.kinostash.android.data.ChineseNames
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.SoundLanguages
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.SoundWish.Companion.AMONG
import app.kinostash.android.data.SoundWish.Companion.CLEAN
import app.kinostash.android.data.SoundWish.Companion.FOREIGN
import app.kinostash.android.data.SoundWish.Companion.ORIGINAL
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.FasterCopy
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.CopyRanker
import app.kinostash.android.player.Sound
import app.kinostash.android.player.SourceFallback
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Copies in the language you want: what their names say, what a film was made in, and which copy is taken. */
class SoundTest {
    private val locale = Locale.getDefault()
    @Before fun setUp() { Locale.setDefault(Locale.ENGLISH); Core.init(TestPlatform("sound")); OfflineDownloads.init() }
    @org.junit.After fun tearDown() = Locale.setDefault(locale)

    private fun copy(name: String, seeds: Int = 50, addon: String = "Torrentio") = StreamItem("Torrentio", addon, "$name\n👤 $seeds 💾 2 GB ⚙️ 1337x", "%040x".format(name.hashCode()), 0, null, emptyList(), null)
    private fun StreamItem?.short() = this?.description?.lineSequence()?.first()

    @Test fun whatNamesSay() {
        fun read(d: String, file: String? = null) = SoundLanguages.read(d, "", file).let { it.languages.joinToString("+") + (if (it.several) "*" else "") + (if (it.original) " o" else "") }
        for ((name, said) in listOf(
            "The Matrix 1999 1080p BluRay x265-RARBG" to "", "Parasite.2019.KOREAN.1080p.BluRay.H264" to "kor", "Oppenheimer.2023.FRENCH.WEBRip.XviD-RZP" to "fra",
            "The Italian Job 2003 1080p BluRay" to "", "The French Dispatch (2021) 1080p" to "", "Dexter Saison 1 FRENCH HDTV" to "fra", "The Matrix Hindi mkv" to "hin", "spanish.mkv" to "", "French 2008 1080p" to "", "English.Vinglish.2012.720p" to "",
            "Snatch.Lo.Strappo.2000.4K.HDR.2160p.BDRemux Ita Eng x265-NAHOM" to "ita+eng", "Oldboy (2003) AC3 5.1 ITA.KOR 2160p H265 HDR10 sub ita.eng" to "ita+kor", "Parasite (2019) BluRay 1080p.H264 Ita Kor AC3 5.1 Sub Ita Eng MIRCrew" to "ita+kor",
            "Il curioso caso di Benjamin Button (2008 ITA/ENG) [1080p x265]" to "ita+eng", "Matrix (1999) 2160p ITA ENG AC3 5.1 SUB ITA ENG by »Đαrk ₹єαρєr«" to "ita+eng",
            "The Matrix [1999 WEB-DL 2160p] [Hybrid] Dub + Original (Eng) + Sub (Rus Eng)" to "eng+rus o", "Логан / Logan [2017 BDRip 720p] [Noir Edition / Нуар издание] Dub + MVO + Ukr + Sub (Rus Ukr Eng) + Original Eng" to "ukr+eng o",
            "Матрица / The Matrix [1999 BDRip] AVO (Goblin) + Original Eng" to "eng+rus o", "Корона / The Crown [S01-02] (2016-2017) WEBRip 720p | NewStudio" to "rus",
            "Dark.S01.GERMAN.DL.1080p.BluRay" to "deu* o", "Reacher.S01.MULTi.1080p.WEB.H264" to "* o", "Matrix 1999 VFF VO 1080p x265" to "fra o", "Game.Of.Thrones.S03.720p - VO + Sub esp" to " o", "Parasite 2019 VOSTFR 1080p" to " o",
            "Pathaan 2023 1080p WEBRip Dual Audio [Hindi English] ESub" to "hin+eng*", "Endgame (2019) HQ HDRip - x264 - [Tam + Tel] - AAC" to "tam+tel", "Squid.Game.S01.DUBBED.1080p.WEBRip" to "eng",
            "Logan HDR [4K UHD 2160p][AC3-5.1 Castellano DTS-5.1-Ingles+Subs][ES-EN]" to "spa+eng", "The Office - Temporada 3 [HDTV 720p][Cap.305_308][AC3 5.1]" to "spa", "Casi.Hermanos.S01E01.2026.WEB-DL.1080p-Dual-Lat" to "spa*",
            "Blade Runner 2049 Dublado dual áudio 720p" to "por*", "Snatch 2000 [1080p.BluRay.H264.AC3] [Lektor PL]" to "pol", "How.to.Rob.a.Bank.2026.CAM.FR.EN-CinemaCity" to "fra+eng",
            "[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle] [ENG][POR-BR][SPA-LA][SPA][ARA][FRE]" to "", "[Omar] Spirited Away [BD 720p x264 AAC Sub(Ara,Jap,Eng,Fre)]" to "",
            "Take.Shelter.2011.SWESUB.LIMITED.BRRiP" to "", "Pacific Rim (2013) WEB-DL DD5.1 NL Subs" to "", "Film 2020 1080p English Subs" to "", "Film.2020.KOR.1080p.ENG.SUB" to "kor",
            "Film 2020 1080p WEB-DL\n👤 5 💾 2 GB ⚙️ Rutor" to "rus", "Film 2020 1080p\n👤 5 ⚙️ ilCorSaRoNeRo" to "ita",
            // Flags: a few of them tell something, a long row is about subtitles.
            "Film 2020 1080p\n👤 5\n🇰🇷" to "kor", "Film 2020 1080p\n👤 5\nDual Audio / 🇬🇧 / 🇮🇳" to "eng+hin*", "Film 2020 1080p-FLUX\n👤 5\n🇬🇧 / 🇯🇵 / 🇷🇺 / 🇮🇹 / 🇵🇹 / 🇪🇸" to "", "Мстители / Avengers (2019) BDRemux 1080p | D P\n👤 5\n🇬🇧 / 🇷🇺" to "rus+eng",
            "Take Shelter 2011 SWESUB\n🇸🇪" to "", "Film 1994 DVDRip (ro sub)\n🇷🇴" to "",
            // Other addons write it out.
            "📂 Film.2020.1080p.WEB\n💾 2.1 GB 👤 120\n🌐 English + Hindi\n🔗 TorrentGalaxy" to "eng+hin*", "🎥 BluRay 🎞️ HEVC\n🎧 Atmos 🔊 7.1 🗣️ Italian\n📦 5 GB" to "ita",
            "" to "", "👤 5" to "",
        )) assertEquals(name, said, read(name))
        assertEquals("the file in a pack says it better", "ita", read("Marvel Collection 1080p\nMarvel/Logan.2017.iTA.1080p.mkv", "Logan.2017.iTA.1080p.mkv"))
        assertEquals("the torrent knows of more", "rus+eng o", read("Матрица / The Matrix [1999 BDRip] AVO + Original Eng", "Matritsa.1999.RUS.BDRip.avi").split(' ').let { it[0].split('+').sortedDescending().joinToString("+") + " " + it[1] })
    }

    /** Whole lists of copies, as many of them in each language as real ones had. */
    private fun list(vararg shares: Pair<String, Int>) = shares.flatMap { (l, n) -> (1..n).map { copy("Film 2001 $l 1080p BluRay-$l$it".replace("  ", " ")) } }

    @Test fun whatAFilmWasMadeIn() {
        fun made(vararg countries: String, copies: List<StreamItem> = emptyList()) = SoundWish.original(countries.toList(), copies).take(1).joinToString()
        assertEquals("eng", made("United States")); assertEquals("kor", made("South Korea")); assertEquals("", made()); assertEquals("", made("Atlantis"))
        assertEquals("in doubt, English", "eng", made("Germany", "United States"))
        assertEquals("The Fifth Element", "eng", made("France", copies = list("" to 60, "ENG" to 20, "RUS" to 20, "FRENCH" to 3)))
        assertEquals("Amélie", "fra", made("France", "Germany", copies = list("" to 40, "FRENCH" to 34, "RUS" to 16, "ENG" to 8)))
        assertEquals("Dark", "deu", made("Germany", "United States", copies = list("" to 60, "GERMAN" to 25, "RUS" to 20)))
        assertEquals("How the Grinch Stole Christmas", "eng", made("Germany", "United States", copies = list("" to 60, "GERMAN" to 2, "RUS" to 20, "ITA ENG" to 8)))
        assertEquals("Spirited Away", "jpn", made("Japan", "United States", copies = list("" to 50, "Japanese English" to 19, "ENG" to 9, "ITA" to 6)))
        assertEquals("Minari is from the US only", "kor", made("United States", copies = list("" to 40, "KOREAN" to 44, "RUS" to 10)))
        assertEquals("nobody says where it's from", "spa", made(copies = list("" to 30, "SPANISH" to 30, "RUS" to 20)))
        assertEquals("a handful of copies tells nothing", "eng", made("Italy", "United Kingdom", copies = list("ITA" to 4, "" to 2)))
        val rrr = SoundWish.original(listOf("India"), list("HINDI" to 42, "TELUGU" to 14, "" to 40))
        assertTrue("any of India's", "tel" in rrr && "hin" in rrr); assertEquals("so what the file begins with is right", emptyList<String>(), SoundWish(null, rrr).tracks)
    }

    @Test fun animationFromTheEast() {
        fun made(vararg countries: String, copies: List<StreamItem> = emptyList()) = SoundWish.original(countries.toList(), copies, drawn = true).joinToString()
        // Hardly any copy says it's Chinese, and a good many are dubbed. (The shows and the shares are real.)
        assertEquals("The Daily Life of the Immortal King", "zho", made("China", copies = list("" to 18, "ENG" to 15, "RUS" to 3, "CHINESE" to 1)))
        assertEquals("A Mortal's Journey", "zho", made("China", copies = list("" to 9, "RUS" to 13)))
        assertEquals("Link Click", "zho", made("Japan", "China", copies = list("" to 20, "ENG" to 27, "CHINESE" to 10, "JAPANESE" to 2))); assertEquals("zho", made("Japan", "China"))
        assertEquals("jpn", made("Japan", copies = list("" to 30, "ENG" to 20))); assertEquals("kor", made("South Korea")); assertEquals("a film with actors may be in English", "eng", SoundWish.original(listOf("Japan"), list("" to 30, "ENG" to 20)).single())
        assertEquals("drawn elsewhere", "eng", made("France", copies = list("" to 60, "ENG" to 20, "RUS" to 20))); assertEquals("eng", made("Japan", "United States"))
    }

    @Test fun chineseNames() {
        for (n in listOf("Xian Ni", "Shen Yin Wangzuo 2", "Douluo Dalu 2: Jueshi Tangmen", "Shiguang Daili Ren", "Guimi Zhi Zhu", "Xian Wang de Richang Shenghuo 3", "Quanzhi Gaoshou", "Xing Chen Bian: Yu Li Cang Hai", "Xīngchén Biàn", "Da Zhu Zai (2023) 2nd Season", "Tunshi Xingkong"))
            assertTrue(n, ChineseNames.isOne(n))
        for (n in listOf("One Piece", "Naruto: Shippuuden", "Shingeki no Kyojin", "Kimetsu no Yaiba", "Sousou no Frieren", "Jujutsu Kaisen", "Bang Dream!", "To Be Hero X", "Long Way Home", "Angelique", "Gintama", "Mushishi", "Steins;Gate", "Kong", "", "2nd Season", "ONA", "鬼滅の刃", "Ao no Exorcist", "Hunter x Hunter"))
            assertFalse(n, ChineseNames.isOne(n))
    }

    /** Kitsu never says where a show is from. Its name may tell, or whoever has it by its IMDb number. */
    @Test fun whereAnAnimeIsFrom() = FakeAddons().use { addons ->
        val cine = addons.addon("Cine", """{"resources":[{"name":"meta","types":["movie","series"],"idPrefixes":["tt"]}],"catalogs":[]}""")
        val kitsu = addons.addon("Kitsu", """{"resources":[{"name":"meta","types":["movie","series"],"idPrefixes":["kitsu"]}],"catalogs":[]}""")
        addons.install()
        fun kitsu(id: Int, name: String, tt: String? = null) = kitsu.answer("/meta/series/kitsu:$id.json", """{"meta":{"id":"kitsu:$id","type":"series","name":"$name"${tt?.let { ""","imdb_id":"$it"""" }.orEmpty()}}}""")
        cine.answer("/meta/series/tt23139038.json", """{"meta":{"id":"tt23139038","type":"series","name":"To Be Hero X","country":"China, Japan"}}""")
        kitsu(48036, "Xian Ni"); kitsu(46672, "To Be Hero X", "tt23139038"); kitsu(12, "One Piece")
        val some = list("" to 8, "ENG" to 6)
        runBlocking {
            fun sound(m: MetaDetail) = TitleActions.sound(m, some).original.single()
            assertEquals("zho", sound(MetaCache.load("series", "kitsu:48036")!!)); assertEquals("jpn", sound(MetaCache.load("series", "kitsu:12")!!))
            // The page is there at once; where it's from follows.
            val hero = MetaCache.load("series", "kitsu:46672")!!
            withTimeout(5_000) { while (MetaCache.get("series", "kitsu:46672")!!.countriesGuessed) delay(20) }
            assertEquals(listOf("China", "Japan"), MetaCache.get("series", "kitsu:46672")!!.countries)
            assertEquals("the page that's open doesn't know yet", "zho", sound(hero)); assertEquals(listOf("zho"), Sound.tracks("kitsu:46672"))
        }
    }

    @Test fun howWellItFits() {
        fun fit(wish: SoundWish, name: String) = wish.fit(copy(name))
        val original = SoundWish(null, listOf("eng")); val german = SoundWish("deu", listOf("eng"))
        assertEquals(CLEAN, fit(original, "F 2001 1080p")); assertEquals(CLEAN, fit(original, "F 2001 ENG 1080p")); assertEquals(AMONG, fit(original, "F 2001 ITA ENG 1080p")); assertEquals(FOREIGN, fit(original, "F 2001 ITA 1080p"))
        assertEquals("Hindi and the original", AMONG, fit(original, "F 2001 Dual Audio Hindi 1080p")); assertEquals(AMONG, fit(original, "F 2001 FRENCH VO 1080p"))
        assertEquals(CLEAN, fit(german, "F 2001 GERMAN 1080p")); assertEquals(AMONG, fit(german, "F 2001 GERMAN DL 1080p")); assertEquals(ORIGINAL, fit(german, "F 2001 1080p"))
        assertEquals("who knows which two", ORIGINAL, fit(german, "F 2001 Dual Audio 1080p")); assertEquals(FOREIGN, fit(german, "F 2001 ITA 1080p"))
        val anime = SoundWish(null, listOf("jpn"))
        assertEquals(AMONG, fit(anime, "F 2001 Dual Audio 1080p")); assertEquals(FOREIGN, fit(anime, "F 2001 English Dubbed 1080p")); assertEquals("dubbed fans", AMONG, fit(anime.copy(language = "eng"), "F 2001 Dual Audio 1080p"))
        val unknown = SoundWish()
        assertEquals(CLEAN, fit(unknown, "F 2001 1080p")); assertEquals(ORIGINAL, fit(unknown, "F 2001 ITA 1080p"))
        assertEquals(CLEAN, fit(SoundWish.ANY, "F 2001 ITA 1080p"))
        // In words.
        assertNull(original.label(copy("F 2001 ENG 1080p"))); assertEquals("English + Italian", original.label(copy("F 2001 ITA ENG 1080p"))); assertEquals("Russian + original", original.label(copy("Ф Фильм 2001 MVO + Original 1080p")))
        assertEquals("German", german.label(copy("F 2001 GERMAN 1080p"))); assertEquals("German + 3 more", german.label(copy("F 2001 ITA ENG FRENCH GERMAN 1080p")))
        assertEquals("Only found it in Italian", original.note(copy("F 2001 ITA 1080p"))); assertNull(original.note(copy("F 2001 1080p")))
        assertEquals("No copy in German: this one has the original sound", german.note(copy("F 2001 1080p")))
    }

    @Test fun theRightOneIsTaken() {
        val hd = QualityPref.of(VideoQuality.P1080); val uhd = QualityPref.of(VideoQuality.P2160)
        val original = SoundWish(null, listOf("eng"))
        fun pick(pref: QualityPref, wish: SoundWish, vararg copies: StreamItem) = StreamPicker.pick(copies.toList(), pref, sound = wish).short()
        val spanish = copy("American Made 2017 Castellano 1080p", 141); val plain = copy("American Made 2017 1080p", 105); val small = copy("American Made 2017 720p", 300)
        assertEquals("before", spanish.short(), StreamPicker.pick(listOf(spanish, plain), QualityPref.BEST).short())
        assertEquals(plain.short(), pick(QualityPref.BEST, original, spanish, plain))
        assertEquals("the right language before the right quality", small.short(), pick(hd, original, spanish, small))
        assertEquals("nothing else there", spanish.short(), pick(hd, original, spanish))
        assertEquals("nobody shares it", spanish.short(), pick(hd, original, spanish, copy("American Made 2017 2160p", 0)))
        assertEquals("you want Spanish", spanish.short(), pick(QualityPref.BEST, SoundWish("spa", listOf("eng")), spanish, plain, small))
        assertEquals("there's no German one", small.short(), pick(QualityPref.BEST, SoundWish("deu", listOf("eng")), spanish, plain, small))
        // Several languages in one: fine, the player finds the right one; but one without them is surer, when it's nearly as good.
        val hybrid = copy("Матрица / The Matrix [1999 WEB-DL 2160p] Dub + Original (Eng)", 378); val clean = copy("The Matrix 1999 2160p BluRay", 219)
        assertEquals(clean.short(), pick(uhd, original, hybrid, clean))
        assertEquals("hardly shared next to it", hybrid.short(), pick(uhd, original, hybrid, copy("The Matrix 1999 2160p REMUX", 40)))
        assertEquals("not for less quality", hybrid.short(), pick(QualityPref.BEST, original, hybrid, copy("The Matrix 1999 720p", 200)))
        // While watching: each quality in the right sound where it can be.
        val all = listOf(hybrid, clean, spanish, plain, copy("Film 2017 ITA 720p", 80))
        assertEquals(listOf(clean, plain, all.last()).map { it.short() }, StreamPicker.perQuality(all, sound = original).map { it.short() })
        // Play waits a little longer when all there is so far is a dub.
        assertEquals(StreamPicker.LONG_WAIT_MS, StreamPicker.patienceMs(spanish, hd, sound = original)); assertEquals(StreamPicker.SHORT_WAIT_MS, StreamPicker.patienceMs(plain, hd, sound = original))
        assertEquals("in lists they come last", listOf(plain, clean, spanish).map { it.short() }, original.order(listOf(spanish, plain, clean)).map { it.short() })
    }

    @Test fun whatYouChooseCounts() {
        val copies = list("" to 40, "GERMAN" to 30, "ITA" to 5)
        assertEquals("deu", Sound.wish(null, "tt8501", copies).original.single())
        assertEquals("remembered, also for the player and with fewer copies", "deu", Sound.wish(null, "tt8501", copies.take(3)).original.single())
        assertEquals(listOf("deu"), Sound.tracks("tt8501"))
        Core.settings.soundLanguage = "en"
        assertEquals(listOf("eng", "deu"), Sound.tracks("tt8501"))
        // Another track, chosen while watching: for this show only.
        TrackMemory.rememberAudio("tt8501", "ita")
        assertEquals("ita", Sound.wish(null, "tt8501", copies).language); assertEquals("eng", Sound.wish(null, "tt8502", copies).language)
        Sound.picked("tt8501", copy("Film 2001 ITA GERMAN 1080p"))
        assertEquals("a copy that has it, too, changes nothing", "ita", TrackMemory.audio("tt8501"))
        Sound.picked("tt8501", copy("Film 2001 English Dubbed 1080p"))
        assertNull("back to what the setting says", TrackMemory.audio("tt8501"))
        // Windows remembers a track by what VLC calls it.
        for ((said, language) in listOf("Japanese" to "jpn", "ja" to "jpn", "Track 2" to "eng", "und" to "eng", "German" to "deu", "ger" to "deu")) { TrackMemory.rememberAudio("tt8504", said); assertEquals(said, language, Sound.wish(null, "tt8504", copies).language) }
        Sound.picked("tt8501", copy("Film 2001 FRENCH 1080p"))
        assertEquals("a copy in another language", "fra", TrackMemory.audio("tt8501"))
        Sound.picked("tt8502", copy("Film 2001 ITA FRENCH 1080p")); assertNull("which of the two?", TrackMemory.audio("tt8502"))
    }

    @Test fun aReplacementSoundsTheSame() {
        TrackMemory.rememberOriginal("tt8503", listOf("eng"), 100)
        val italian = copy("Film 2001 ITA 1080p", 900); val other = copy("Film 2001 720p", 90); val on = copy("Film 2001 1080p WEB", 30); val italian2 = copy("Film 2001 ITA 720p", 20)
        val ranker = CopyRanker.of({ "movie" }, { "tt8503" }); val pref = QualityPref.BEST
        fun next(current: StreamItem, vararg copies: StreamItem) = SourceFallback(ranker).candidate(copies.toList(), current, pref, SourceFallback.Reason.FAILED_MIDWAY).short()
        assertEquals("another quality rather than another language", other.short(), next(on, italian, other, italian2))
        assertEquals("you were watching it in Italian", italian2.short(), next(italian, other, italian2, on))
        // A stuck download, too.
        val item = OfflineDownloads.enqueue(on, DownloadMeta("Film", null, "movie", "tt8503", "tt8503", "Film", null, null, null))!!
        try { assertEquals(other.short(), FasterCopy.pick(listOf(italian, other), item).short()) } finally { OfflineDownloads.store.remove(item.id) }
    }
}
