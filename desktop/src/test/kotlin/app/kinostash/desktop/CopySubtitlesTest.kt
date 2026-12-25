package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.OtherEpisodes
import app.kinostash.android.data.QualityPref
import app.kinostash.android.data.SoundLanguages
import app.kinostash.android.data.SoundWish
import app.kinostash.android.data.SoundWish.Companion.MAYBE
import app.kinostash.android.data.SoundWish.Companion.NO
import app.kinostash.android.data.SoundWish.Companion.YES
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamPicker
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.Sound
import app.kinostash.android.player.TrackMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Copies with subtitles you can read, and of the episode you asked for: what their real names say, and which one is taken. */
class CopySubtitlesTest {
    private val locale = Locale.getDefault()
    @Before fun setUp() { Locale.setDefault(Locale.ENGLISH); Core.init(TestPlatform("copysubs")) }
    @org.junit.After fun tearDown() = Locale.setDefault(locale)

    private val donghua = SoundWish(null, listOf("zho"), reads = "eng"); private val anime = SoundWish(null, listOf("jpn"), reads = "eng")
    /** As Torrentio has them: the torrent's name, the file's, how many share it. */
    private fun copy(torrent: String, file: String? = null, seeds: Int = 50, hash: String = "%040x".format((torrent + file).hashCode())) =
        StreamItem("Torrentio", "Torrentio", listOfNotNull(torrent, file).joinToString("\n") + "\n👤 $seeds 💾 500 MB ⚙️ NyaaSi", hash, 0, null, emptyList(), file?.substringAfterLast('/'))
    private fun StreamItem?.short() = this?.description?.lineSequence()?.first()

    @Test fun whatNamesSay() {
        fun read(name: String) = SoundLanguages.read(name).reading.let { r -> (r.languages.sorted() + listOfNotNull("several".takeIf { r.several }, "none".takeIf { r.none }, "fans".takeIf { r.fans }, "service".takeIf { r.service })).joinToString(" ") }
        for ((name, said) in listOf(
            // English
            "Stellar.Transformation.(Xingchen.Bian) S01-S04 Chinese Donghua w Hardcode Eng Subs" to "eng", "Throne.Of.Seal.S01E001-S02E093.Chinese.Donghua.w.English.HardSubs Edited for Content.(EFC)" to "eng",
            "Swallowed.Star.2160p.10Bit.S01E001-S04E143.x265.HEVC.EngSoftSubs.(EFC)" to "eng", "Film 2020 1080p English Subbed" to "eng", "Film.2020.KOR.1080p.ENG.SUB" to "eng", "Pathaan 2023 1080p Dual Audio [Hindi English] ESub" to "eng",
            // Several
            "[Erai-raws] Sousou no Frieren - 01 ~ 28 [1080p][HEVC][Multiple Subtitle]" to "several", "[Judas] Mob Psycho 100 [BD 1080p][Dual-Audio][Multi-Subs]" to "several fans", "Show.S01E03.1080p.WeTV.WEB-DL.ZHO.AAC2.0.H.264.MSubs-ToonsHub" to "several",
            "[SubsPlease] Sousou no Frieren - 05 (1080p)" to "fans", "[HuangSubs] Shrouding the Heavens Episodes 1-169 (4K) (Zhe Tian 遮天)" to "fans", "[Hall_of_C] 诛仙 Zhu Xian (Jade Dynasty) - Season 1" to "fans", "[Shridhuu][1080p] Renegade Immortal - 仙逆 - EP172" to "fans",
            "The.Notebook.S01E03.1080p.CR.WEB-DL.AAC2.0.H.264" to "service",
            // Other languages
            "Lord of Mysteries S00E18 SUBFRENCH 1080p CR WEB-DL AAC2.0 x264-Tsundere-Raws (VOSTFR)" to "fra service", "[GM-Team][国漫][斗罗大陆][Soul Land][2018][100][HEVC][GB][4K]" to "zho", "[喵萌奶茶屋&LoliHouse] 葬送的芙莉莲 / Sousou no Frieren - 05 [简繁日内封字幕]" to "zho",
            "[Nekomoe] Film [CHS_JP]" to "zho", "某部番 [中英双语字幕]" to "eng zho", "Dou Po Cangqiong [ONA] [1-240] [RUS(int) CHI+Sub] [1080p]" to "rus", "Take.Shelter.2011.SWESUB.BRRiP" to "swe", "Oldboy (2003) ITA.KOR 1080p sub ita.eng" to "eng ita", "[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle] [ENG][SPA][FRE]" to "eng fra spa several",
            "Gisaengchung.2019.KORSUB.HDRip" to "kor", "Film 2020 1080p Legendado" to "por", "[PuyaSubs!] Konosuba - 05" to "spa",
            // None
            "[Beatrice-Raws] Kimetsu no Yaiba 03 [BDRip 1080p HEVC]" to "none", "Frieren - 05 (AT-X 1440x1080 MPEG2 AAC).ts" to "none", "[ToonsHub] Oshi no Ko S03E08 1080p ABEMA WEB-DL" to "none",
            // Nothing: titles don't count.
            "大主宰 | The Great Ruler S1 (4K | 2160p HEVC No-Chi-Hardsub)" to "", "The Sub 2019 1080p BluRay" to "fans", "Submarine 2010 1080p BluRay x264" to "", "Subway.1985.1080p.BluRay" to "", "Perfect.World.S01E97.1080p.WEB-DL.AAC.H264-MiniTV" to "", "Film.2022.23 GB.BluRay" to "",
        )) assertEquals(name, said, read(name))
    }

    @Test fun whoCanReadThem() {
        fun reads(wish: SoundWish, name: String) = wish.reading(copy(name))
        assertEquals(NO, reads(donghua, "Боевой континент 2 / Soul Land 2: The Peerless Tang Clan [ONA] [001-170] [RUS(int) CHI+Sub] [1080p]")); assertEquals(NO, reads(donghua, "[GM-Team][国漫][沧元图][The Demon Hunter][2023][05][GB][4K HEVC 10Bit]"))
        assertEquals("a release for France", NO, reads(anime, "Solo.Leveling.S02E12.VOSTFR.1080p.WEB.x264")); assertEquals("they have it on Crunchyroll, but this one is French", NO, reads(anime, "Link Click S02 MULTi 1080p WEB x264 AAC -Tsundere-Raws (CR) (VF, FRENCH, VOSTFR)"))
        assertEquals("a dub comes with subtitles for the original", YES, reads(anime, "Frieren S01E05 1080p Dual Audio HEVC")); assertEquals(YES, reads(donghua, "Lord of Mysteries S01E03 1080p CR WEB-DL AAC2.0 H.264-VARYG"))
        assertEquals("nobody says", MAYBE, reads(donghua, "Perfect.World.S01E97.2021.1080p.WEB-DL.AAC.H264-MiniTV")); assertEquals("for everybody", MAYBE, reads(anime, "Attack on Titan - S01 (BD 1080p) (Multi-Audio) (German)"))
        assertEquals("all of them are listed", NO, reads(anime.copy(reads = "nld"), "[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle] [ENG][SPA][FRE]")); assertEquals(YES, reads(anime.copy(reads = "fra"), "[Erai-raws] Frieren - 05 [1080p][Multiple Subtitle] [ENG][SPA][FRE]"))
        assertEquals("you don't need any", YES, reads(SoundWish(null, listOf("eng")), "Film 2001 VOSTFR 1080p"))
    }

    @Test fun theOneYouCanReadIsTaken() {
        val hd = QualityPref.of(VideoQuality.P1080)
        fun pick(wish: SoundWish, vararg c: StreamItem, pref: QualityPref = hd) = StreamPicker.pick(c.toList(), pref, sound = wish)
        // "Throne of Seal": the Russian release is shared by more.
        val russian = copy("Трон отмеченный Богом / Shen Yin Wangzuo / Throne of Seal 2nd Season [182 182] [RUS(int) CHI+Sub] [2022 WEB-DL] [1080p]", "Shen.yin.wang.zuo.070.mkv", 13)
        val english = copy("[HuangSubs] Throne of Seal Complete Series (1080p) (Shen Yin Wangzuo 神印王座)", "[YueHuang] Throne of Seal - 070 [1080p.HEVC.AAC].mkv", 3)
        assertEquals(english, pick(donghua, russian, english)); assertEquals("before", russian, pick(donghua.copy(reads = null), russian, english))
        assertEquals("better than nothing", russian, pick(donghua, russian)); assertEquals("nobody shares the other one", russian, pick(donghua, russian, copy("[HuangSubs] Throne of Seal (1080p)", null, 0)))
        // It doesn't say, and is shared a little more: then the one that can't go wrong.
        val quiet = copy("Attack on Titan ALL SEASONS 1080p WEBRip 10bits x265-Rapta", null, 284); val multi = copy("[Judas] Attack on Titan (Season 1-4) [1080p][Multi-Subs]", null, 120)
        assertEquals(multi, pick(anime, quiet, multi)); assertEquals("not for one hardly shared", quiet, pick(anime, quiet, copy("[Judas] Attack on Titan [1080p][Multi-Subs]", null, 12)))
        assertEquals("few either way", "[HuangSubs] X 1080p", pick(donghua, copy("X 1080p WEB-DL-MiniTV", null, 12), copy("[HuangSubs] X 1080p", null, 6)).short())
        // Play waits for others while all there is is Russian; and says so when that's all there is.
        assertEquals(StreamPicker.LONG_WAIT_MS, StreamPicker.patienceMs(russian, hd, sound = donghua))
        assertEquals("Only found it with Russian subtitles", donghua.note(russian)); assertEquals("Only found it with subtitles in another language", donghua.note(copy("Фильм / X S01 1080p MVO + Original"))); assertEquals("Only found it in Russian", donghua.note(copy("Фильм / X S01 1080p MVO")))
        assertEquals("Only found it with no subtitles", anime.note(copy("[Beatrice-Raws] X 1080p"))); assertNull(donghua.note(english)); assertNull(donghua.note(quiet))
        // Next to them in the list, and in which order.
        assertEquals(listOf("Russian subtitles", null, "Several subtitles", "English subtitles", "No subtitles"), listOf(russian, english, multi, copy("X 1080p EngSubs"), copy("[Beatrice-Raws] X 1080p")).map(donghua::subtitles))
        assertNull("the sound is in English already", anime.copy(language = "eng").subtitles(copy("X 1080p Dual Audio [Multi-Subs]"))); assertNull(SoundWish(null, listOf("eng")).subtitles(multi))
        assertEquals(listOf(english, quiet, russian), donghua.order(listOf(russian, english, quiet))); assertEquals("With subtitles in other languages, or none", donghua.heading(donghua.group(russian)))
        // While watching, each quality the same way.
        assertEquals(listOf(english), StreamPicker.perQuality(listOf(russian, english), sound = donghua))
    }

    @Test fun whenYouNeedSome() {
        val copies = List(12) { copy("Show S01E0$it 1080p") }
        TrackMemory.rememberOriginal("tt71", listOf("zho"), 100); TrackMemory.rememberOriginal("tt72", listOf("eng"), 100); TrackMemory.rememberOriginal("tt73", listOf("deu"), 100)
        fun reads(id: String) = Sound.wish("series", id, copies).reads
        assertEquals("eng", reads("tt71")); assertNull("made in English", reads("tt72")); assertEquals("eng", reads("tt73")); assertNull("nobody knows what it's in", reads("tt74"))
        Core.settings.subtitleLanguage = "de"; assertEquals("deu", reads("tt71")); assertEquals("deu", reads("tt72")); assertNull(reads("tt73"))
        // Chosen for one show; switched off for one (they may be in the picture already).
        TrackMemory.rememberSubtitles("tt71", "fr"); TrackMemory.rememberSubtitles("tt72", null); assertEquals("fra", reads("tt71")); assertEquals("deu", reads("tt72"))
        Core.settings.subtitleLanguage = ""; assertNull("never any", reads("tt72")); assertEquals("fra", reads("tt71"))
        Core.settings.subtitleLanguage = "en"
    }

    @Test fun otherEpisodes() {
        fun marks(id: String, vararg c: StreamItem, title: String? = null) = OtherEpisodes.mark(id, c.toList(), title).map { it.other }
        // "Stellar Transformation": asked for the first season's fifth, the addon had these.
        val right = copy("[GuodongSubs][finished subs]", "[Season 1]/[Guodongsubs][Xing Chen Bian][Stellar Transformations][1080P][English][Hardsub][05].mkv", 1); val s1 = copy("Stellar.Transformation S01-S05E21 w Hardcode EngSubs", "Season 01/Stellar.Transformation.(Xingchen.Bian).S01E05.(005).mkv", 0, "aa")
        val s7 = copy("Stellar Transformation Season 7 (Best English Subtitles) 星辰变 第7季 4K", "[GM-Team][国漫][星辰变 第7季][Stellar Transformation Ⅶ][2026][05][HEVC][GB][4K].mp4", 5); val s2 = copy("Stellar.Transformation S01-S05E21 w Hardcode EngSubs", "Season 02/Stellar.Transformation.S02E05.(017).mkv", 0, "aa")
        val s7too = copy("Xingchen Bian Season 7 1080p", "Stellar Transformation - S7E05.mkv", 3)
        assertEquals(listOf("S7E5", null, null, "S2E5", "S7E5"), marks("tt15788086:1:5", s7, right, s1, s2, s7too))
        assertEquals("nothing's the one asked for: who knows how they count", List(3) { null }, marks("tt15788086:1:5", s7, s2, s7too))
        assertEquals("the second season's, by TMDB's number", listOf(null, "S7E5", null), marks("tmdb:99:2:5", s2, s7too, right))
        assertEquals("in the same torrent there's no doubt", listOf(null, "S1E5"), marks("tt15788086:2:5", s2, s1)); assertEquals(listOf(null, null), marks("kitsu:12:5", s1, s7))
        // Nothing takes one of those by itself, though more people share it.
        val list = OtherEpisodes.mark("tt15788086:1:5", listOf(s7, s7too, right)); assertEquals(right.key, StreamPicker.pick(list, QualityPref.BEST, sound = donghua)!!.key); assertEquals(right.key, StreamPicker.pick(list, QualityPref.BEST)!!.key)
        assertEquals("nor to change to", emptyList<String>(), StreamPicker.perQuality(list, sound = donghua).mapNotNull { it.other }); assertEquals("they're at the end of the list", listOf(null, "S7E5", "S7E5"), donghua.order(list).map { it.other }); assertEquals(listOf(null, "S7E5", "S7E5"), SoundWish.ANY.order(list).map { it.other })
        assertEquals("By their names, these are other episodes", donghua.heading(donghua.group(list[0]))); assertNull(donghua.note(list[0]))
        // Seasons that are counted differently: IMDb's third of "Demon Slayer" is the second for others, or an arc with a first of its own.
        val arc = copy("[EMBER] Kimetsu no Yaiba (2021) (Season 2 Part 02) [1080p] (Entertainment District Arc)", "S02E05-Things Are Gonna Get Real Flashy!!.mkv"); val own = copy("Kimetsu no Yaiba: Yuukaku-hen [S01] (2021) WEBRip 1080p", "[AniFilm] Kimetsu no Yaiba - Yuukaku-hen - 05 [1080p].mkv")
        assertEquals(listOf(null, null, null), marks("tt9335498:3:5", copy("Demon Slayer S03 1080p", "Demon.Slayer.S03E05.1080p.mkv"), arc, own))
        // Counted through all the seasons.
        assertEquals(listOf(null, null), marks("tt19902148:1:30", copy("Throne of Seal S01 1080p", "Throne.of.Seal.S01E30.mkv"), copy("Throne.Of.Seal.S01E001-S02E146.(EFC)", "S02/Throne.Of.Seal.S02E030.mkv")))
        assertEquals(listOf(null, null), marks("tt19902148:1:70", copy("Throne of Seal S01 1080p", "Throne.of.Seal.S01E70.mkv"), copy("Throne.Of.Seal.S01-S02", "Throne.Of.Seal.S02E70.mkv")))
        // All its seasons are named, a "Complete Series" is, somebody mistyped it, or the show itself is called that.
        val first = copy("Tokyo Ghoul S01 1080p", "Tokyo.Ghoul.S01E05.mkv")
        assertEquals(List(4) { null }, marks("tt3741634:1:5", first, copy("[DB] Tokyo Ghoul (Complete Series OVAs) (Tokyo Ghoul √A re 2nd Season)", "Tokyo Ghoul/[DB]Tokyo Ghoul_-_05_(BD1080p).mkv"), copy("[DB] Tokyo Ghoul (Season 1 2 3)", "[DB]Tokyo Ghoul_-_05_(BD1080p).mkv"), copy("[ToonsHub] Tokyo Ghoul S01E05 1080p", "Tokyo.Ghoul.S57E05.mkv")))
        val two = copy("Soul Land Season 2 1080p", "Soul Land Season 2 - 05.mkv"); val one = copy("Soul Land 2 S01 1080p", "Soul.Land.2.S01E05.mkv")
        assertEquals(listOf(null, null), marks("tt28022382:1:5", one, two, title = "Soul Land 2: The Peerless Tang Clan")); assertEquals(listOf(null, "S2E5"), marks("tt8948436:1:5", copy("Soul Land S01", "Soul.Land.S01E05.mkv"), two, title = "Soul Land"))
        // Your own link is what you say it is.
        assertTrue(marks("tt3741634:1:5", first, s7too.copy(addonName = "Your link")).all { it == null })
    }
}
