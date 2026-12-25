package app.kinostash.desktop

import app.kinostash.android.data.FileTitle
import app.kinostash.android.data.FileTitle.Read
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a video's file name says it is. */
class FileTitleTest {
    private fun check(vararg want: Pair<String, Read?>) {
        // (Whether it's a pack, and surely a release, is looked at below.)
        fun Read?.bare() = this?.copy(pack = false, release = false)
        val wrong = want.mapNotNull { (name, read) -> FileTitle.read(name).let { got -> if (got.bare() == read.bare()) null else "$name\n   want $read\n   got  $got" } }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }

    @Test fun films() = check(
        "Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-FLUX.mkv" to Read("Dune Part Two", 2024),
        "Oppenheimer (2023) [1080p] [WEBRip] [5.1] [YTS.MX]" to Read("Oppenheimer", 2023),
        "Inception.2010.1080p.BluRay.x264.YIFY.mp4" to Read("Inception", 2010),
        "The Shawshank Redemption 1994 REMASTERED 1080p BluRay x265" to Read("The Shawshank Redemption", 1994),
        "Blade.Runner.2049.2017.1080p.BluRay.x264-SPARKS" to Read("Blade Runner 2049", 2017),
        "Blade.Runner.2049.1080p.BluRay.x264" to Read("Blade Runner 2049"),
        "1917.2019.2160p.UHD.BluRay.REMUX.mkv" to Read("1917", 2019),
        "2012.2009.720p.BRRip.avi" to Read("2012", 2009),
        "2012.720p.BRRip.avi" to Read("2012"),
        "2001.A.Space.Odyssey.1968.1080p.BluRay.mkv" to Read("2001 A Space Odyssey", 1968),
        "Wonder.Woman.1984.2020.IMAX.1080p.WEB-DL.mkv" to Read("Wonder Woman 1984", 2020),
        "Wonder.Woman.1984.1080p.mkv" to Read("Wonder Woman", 1984),
        "www.TamilBlasters.cam - Leo (2023) Tamil HDRip - 1080p.mkv" to Read("Leo", 2023),
        "www.Torrenting.com - Parasite.2019.KOREAN.1080p.BluRay.x264" to Read("Parasite", 2019),
        "Mad.Max.Fury.Road.2015.1080p.mkv" to Read("Mad Max Fury Road", 2015),
        "Apocalypse.Now.EXTENDED.1080p.BluRay.mkv" to Read("Apocalypse Now"),
        "Das Boot AKA The Boat 1981 Director's Cut 1080p" to Read("Das Boot", 1981, also = listOf("The Boat")),
        "Дюна: Часть вторая / Dune: Part Two (2024) WEB-DL 1080p" to Read("Dune: Part Two", 2024, also = listOf("Дюна: Часть вторая")),
        "Паразиты / Parasite / Gisaengchung [2019 UHD BDRemux 2160p HDR10 HDR10+ Dolby Vision] [KOR] Dub" to Read("Parasite", 2019, also = listOf("Gisaengchung", "Паразиты")),
        "[VisionXpert] Kimi no Na wa (Your Name) 2016 [2160p] [HYBRiD - Dolby Vision & HDR10]" to Read("Kimi no Na wa (Your Name)", 2016, also = listOf("Kimi no Na wa", "Your Name")),
        "Ocean's 11.mkv" to Read("Ocean's 11"),
        "Star Wars Episode 04 - A New Hope (1977) 2160p HDR.mkv" to Read("Star Wars Episode 04 - A New Hope", 1977),
        "Films/Dune (2021)/Dune.2021.1080p.mkv" to Read("Dune", 2021),
        "Amélie.2001.FRENCH.1080p.BluRay.mkv" to Read("Amélie", 2001),
        "Mission.Impossible.Dead.Reckoning.Part.One.2023.1080p.WEBRip.DD5.1.x264-CM.mkv" to Read("Mission Impossible Dead Reckoning Part One", 2023),
        "Se7en.1995.mkv" to Read("Se7en", 1995),
        "Heat.mkv" to Read("Heat"),
        "My Holiday Video.mp4" to Read("My Holiday Video"),
        "Charlotte's Web (2006) 720p.mkv" to Read("Charlotte's Web", 2006),
        "Cam.2018.1080p.NF.WEB-DL.mkv" to Read("Cam", 2018),
        "The.French.Dispatch.2021.1080p.mkv" to Read("The French Dispatch", 2021),
        "The.French.Connection.1080p.BluRay.mkv" to Read("The French Connection"),
        "Ocean's Eleven (2001).mkv" to Read("Ocean's Eleven", 2001),
        "Everything_Everywhere_All_at_Once_2022_1080p.mkv" to Read("Everything Everywhere All at Once", 2022),
        "300.2006.1080p.mkv" to Read("300", 2006),
        "Ex.Machina.2014.4K.HDR.2160p.mkv" to Read("Ex Machina", 2014),
        "[YTS.MX] Barbie (2023).mp4" to Read("Barbie", 2023),
        "WALL.E.2008.2160p.UHD.BluRay.x265.mkv" to Read("WALL E", 2008),
        "1080p.Star.Wars.IV.A.New.Hope.1977.HDTVRip.mkv" to Read("Star Wars IV A New Hope", 1977),
        "sintel-1024-surround.mp4" to Read("sintel-1024-surround"),
    )

    @Test fun episodes() = check(
        "Severance.S02E03.Who.Is.Alive.2160p.ATVP.WEB-DL.mkv" to Read("Severance", null, 2, 3),
        "Severance/Season 2/S02E03 - Who Is Alive.mkv" to Read("Severance", null, 2, 3),
        "Severance.S02.1080p.WEB/S02E03.mkv" to Read("Severance", null, 2, 3),
        "The Office (US) (2005) - S03E05 - Initiation.mkv" to Read("The Office (US)", 2005, 3, 5, also = listOf("The Office")),
        "The.Office.US.S03E05.720p.BluRay.mkv" to Read("The Office US", null, 3, 5, also = listOf("The Office")),
        "Doctor Who (2005) - Temporada 1 [HDTV 720p][Cap.101][AC3 5.1 Castellano][www.site.com].mkv" to Read("Doctor Who", 2005, 1, 1),
        "Separacion [4k 2160p][Cap.203](site.com).mkv" to Read("Separacion", null, 2, 3),
        "Doctor.Who.S01X01.Children.in.Need.avi" to Read("Doctor Who", null, 1, 1),
        "Дом дракона / House of the Dragon / Сезон: 1 / Серии: 1-10 из 10 [2022 HEVC HDR10 WEB-DL 2160p 4K]" to Read("House of the Dragon", 2022, 1, also = listOf("Дом дракона")),
        "Doctor.Who.2005.S01E01.1080p.mkv" to Read("Doctor Who", 2005, 1, 1),
        "Battlestar Galactica (2003) - S01E02 - Water.mkv" to Read("Battlestar Galactica", 2003, 1, 2),
        "breaking bad s05e14 ozymandias.mp4" to Read("breaking bad", null, 5, 14),
        "Friends - 1x02 - The One With.avi" to Read("Friends", null, 1, 2),
        "Friends.S10E17-E18.The.Last.One.mkv" to Read("Friends", null, 10, 17, 18),
        "Show.Name.S01E01E02.1080p.mkv" to Read("Show Name", null, 1, 1, 2),
        "The Bear Season 3 Episode 4.mkv" to Read("The Bear", null, 3, 4),
        "1923.S02E01.1080p.WEB.h264-ETHEL" to Read("1923", null, 2, 1),
        "24.S01E01.DVDRip.avi" to Read("24", null, 1, 1),
        "S.W.A.T.2017.S01E01.720p.mkv" to Read("S W A T", 2017, 1, 1),
        "Severance.S02.2160p.ATVP.WEB-DL.DDP5.1.Atmos" to Read("Severance", null, 2),
        "Breaking Bad Season 1 Complete 720p BluRay" to Read("Breaking Bad", null, 1),
        "The.Wire.Seasons.1-5.1080p.BluRay" to Read("The Wire", null, 1),
        "Chernobyl.2019.S01.COMPLETE.1080p" to Read("Chernobyl", 2019, 1),
        "The.Sopranos.S01-S06.1080p.BluRay" to Read("The Sopranos", null, 1),
    )

    @Test fun anime() = check(
        "[SubsPlease] Sousou no Frieren - 05 (1080p) [ABCD1234].mkv" to Read("Sousou no Frieren", null, null, 5),
        "[Erai-raws] One Piece - 1071v2 [1080p][Multiple Subtitle].mkv" to Read("One Piece", null, null, 1071),
        "[Judas] Shingeki no Kyojin S4 - 05.mkv" to Read("Shingeki no Kyojin", null, 4, 5),
        "[HorribleSubs] Steins;Gate 0 - 12 [720p].mkv" to Read("Steins;Gate 0", null, null, 12),
        "[EMBER] Vinland Saga S02E07 [1080p] [HEVC WEBRip].mkv" to Read("Vinland Saga", null, 2, 7),
        "[ASW] Dandadan - 03 [1080p HEVC x265 10Bit][AAC].mkv" to Read("Dandadan", null, null, 3),
        "[AniFilm] Vinland Saga 2nd Season - 07 [TV] [WEBRip 1080p x265].mkv" to Read("Vinland Saga", null, 2, 7),
        "[NewbSubs] Shingeki no Kyojin 05 (1080p Blu-ray x265 Dual Audio)[31361C90].mkv" to Read("Shingeki no Kyojin", null, null, 5),
        "Sousou no Frieren 05.mkv" to Read("Sousou no Frieren", null, null, 5),
    )

    @Test fun nothingInIt() = check("" to null, ".mkv" to null, "[YTS]" to Read("YTS"), "1080p.mkv" to null)

    @Test fun filesOfAPack() {
        assertEquals(2 to 3, FileTitle.episode("Severance.S02.1080p/Severance.S02E03.mkv"))
        assertEquals(2 to 4, FileTitle.episode("Severance/Season 2/04 - Woe's Hollow.mkv"))
        assertEquals(1 to 12, FileTitle.episode("[Judas] Show - 12.mkv", season = 1))
        assertEquals(null to 7, FileTitle.episode("[Judas] Show - 07 [1080p].mkv"))
        assertNull(FileTitle.episode("Extras/Behind the Scenes.mkv", season = 1))
        assertEquals(3 to 5, FileTitle.episode("Friends 3x05.avi", season = 1))
        assertEquals(3 to 5, FileTitle.episode("The Office Season 3/305 - Initiation.avi"))
    }

    @Test fun packs() {
        for (n in listOf(
            "Severance.S02.2160p.ATVP.WEB-DL", "Breaking Bad Season 1 Complete 720p", "Breaking Bad - The Complete Series (2008-2013) 1080p", "The Lord of the Rings Trilogy 1080p BluRay",
            "The Matrix Collection (1999-2021) 2160p", "Back to the Future Complete Trilogy 720p", "Harry Potter 8-Film Collection 1080p", "The.Sopranos.S01-S06.1080p.BluRay",
        )) assertTrue(n, FileTitle.read(n)!!.pack)
        for (n in listOf("Dune.2021.1080p.mkv", "Severance.S02E03.mkv", "[SubsPlease] Frieren - 05.mkv", "The Bone Collector 1999 1080p", "The Collection 2012 1080p BluRay", "Trilogy.mkv", "The Complete Unknown.mkv", "Friends.S10E17-E18.mkv"))
            assertFalse(n, FileTitle.read(n)!!.pack)
        assertEquals("The Lord of the Rings", FileTitle.read("The Lord of the Rings Trilogy 1080p BluRay")!!.name)
        assertEquals("Breaking Bad", FileTitle.read("Breaking Bad - The Complete Series (2008-2013) 1080p")!!.name)
        assertEquals("The Matrix", FileTitle.read("The Matrix Collection (1999-2021) 2160p")!!.name)
    }

    /** The way Chinese groups name things: "[who][kind][name][English name][year][episode][…]". */
    @Test fun allOfItInBrackets() {
        fun of(s: String) = FileTitle.read(s)!!.let { r -> listOf(r.name, r.also, r.year, r.season, r.episode, r.pack, r.isSeries) }
        assertEquals(listOf("Oriental Martial Academy", listOf("东大高武学院"), 2026, null, 23, false, true), of("[GM-Team][国漫][东大高武学院][Oriental Martial Academy][2026][23][GB][4K HEVC 10Bit]"))
        assertEquals(listOf("Throne of Seal", listOf("神印王座"), 2022, null, 105, false, true), of("[GM-Team][国漫][神印王座][Throne of Seal][2022][105][AVC][GB][1080P].mp4"))
        assertEquals(listOf("Oriental Martial Academy", listOf("东大高武学院"), 2026, null, null, true, true), of("[GM-Team][国漫][东大高武学院][Oriental Martial Academy][2026][01-09][GB][4K HEVC 10Bit][V2]"))
        assertEquals(listOf("Tales of Demons and Gods", listOf("妖神记 第8季 黑狱篇"), 2024, 8, 12, false, true), of("[GM-Team][国漫][妖神记 第8季 黑狱篇][Tales of Demons and Gods 8th Season][2024][12][AVC][GB][1080P]"))
        assertEquals(listOf("Soul Land II: The Peerless Tang Clan", listOf("斗罗大陆II 绝世唐门"), 2023, null, 7, false, true), of("[GM-Team][国漫][斗罗大陆Ⅱ 绝世唐门][Soul Land Ⅱ：The Peerless Tang Clan][2023][07][AVC][GB][1080P]"))
        assertEquals("a film", listOf("Shrouding the Heavens-The Imperial Path", listOf("遮天剧场版 背棺战王腾"), 2026, null, null, false, false), of("[GM-Team][国漫][遮天剧场版 背棺战王腾][Shrouding the Heavens-The Imperial Path][2026][HEVC][GB][4K]"))
        assertEquals(listOf("Sousou no Frieren", emptyList<String>(), null, null, 5, false, true), of("[Nekomoe kissaten][Sousou no Frieren][05][1080p][JPSC].mp4"))
        assertEquals(listOf("Oshi no Ko", listOf("我推的孩子"), null, null, 12, false, true), of("【喵萌奶茶】★07月新番★[我推的孩子/Oshi no Ko][12][1080p][简日双语]"))
        assertEquals("not by whom", "Severance", FileTitle.read("[Severance][05][1080p].mkv")!!.name)
        // The usual kind stays what it was.
        assertEquals("Sousou no Frieren", FileTitle.read("[SubsPlease] Sousou no Frieren - 05 (1080p) [ABCD1234].mkv")!!.name)
        // Among others in a pack, and on a page of its own.
        assertEquals(null to 105, FileTitle.episode("Throne of Seal/[GM-Team][国漫][神印王座][Throne of Seal][2022][105][AVC][GB][1080P].mp4"))
        assertEquals("Episode 105", FileTitle.label("[GM-Team][国漫][神印王座][Throne of Seal][2022][105][AVC][GB][1080P].mp4"))
    }

    @Test fun surelyAReleaseOrJustAName() {
        assertTrue(FileTitle.read("Heat.1080p.BluRay.mkv")!!.release)
        assertTrue(FileTitle.read("Heat (1995) x265.mkv")!!.release)
        for (n in listOf("Heat.mkv", "Home.mp4", "My Holiday Video.mp4", "Web of Lies.mkv", "Max.mkv")) assertFalse(n, FileTitle.read(n)!!.release)
    }

    @Test fun bonusMaterial() {
        for (n in listOf(
            "Heat.1995.1080p/Sample/heat-sample.mkv", "Heat.1995.1080p/sample.mkv", "Heat (1995)/Featurettes/On set.mkv", "Show S01/Extras/Bloopers.mkv", "Heat.1995.1080p.Sample.mkv", "Heat (1995) - Trailer.mkv",
            "Show/NCOP1.mkv", "[Group] Show - NCED 02 [1080p].mkv", "Heat (1995)/Heat (1995) - Behind the Scenes.mkv", "Show S01/Show.S01.Extras.Deleted.Scenes.mkv",
        )) assertTrue(n, FileTitle.isExtra(n))
        for (n in listOf(
            "The Interview (2014).mkv", "The.Interview.2014.1080p.mkv", "Interview with the Vampire (1994).mkv", "Extras/Extras.S01E01.mkv", "Extras.S01E03.720p.mkv", "The Menu (2022)/The Menu (2022).mkv",
            "The.Menu.2022.2160p.mkv", "Trailer Park Boys S01E01.mkv", "Heat.1995.1080p.mkv", "Heat.mkv", "Show/Show.S01E04.The.Interview.mkv",
        )) assertFalse(n, FileTitle.isExtra(n))
    }

    @Test fun whatToCallAFile() {
        assertEquals("Who Is Alive", FileTitle.label("Severance.S02/Severance.S02E03.Who.Is.Alive.2160p.WEB-DL.mkv"))
        assertEquals("Severance S02E03", FileTitle.label("Severance.S02E03.2160p.WEB-DL.mkv"))
        assertEquals("Woe's Hollow", FileTitle.label("Season 2/04 - Woe's Hollow.mkv"))
        assertEquals("Lecture 3 Limits", FileTitle.label("Course/Lecture 3 Limits.mp4"))
        assertEquals("Sousou no Frieren - 05", FileTitle.label("[SubsPlease] Sousou no Frieren - 05 (1080p) [ABCD1234].mkv"))
        assertEquals("1080p", FileTitle.label("a/1080p.mkv"))
    }

    @Test fun videos() {
        assertTrue(FileTitle.isVideo("a.MKV")); assertTrue(FileTitle.isVideo("b.m2ts")); assertFalse(FileTitle.isVideo("c.srt")); assertFalse(FileTitle.isVideo("mkv"))
    }
}
