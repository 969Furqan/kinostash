package app.kinostash.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What Kinostash does with what it's started with, and what it tells Windows it can open. */
class OpeningTest {
    @Test fun aFilmOnThisComputerPlays() {
        val f = File(Files.createTempDirectory("ks-open").toFile(), "The.Big.Film.2019.1080p.BluRay.x264-GRP.mkv").apply { writeText("x") }
        for (what in listOf(f.path, f.toURI().toString())) {
            val r = Opening.film(what)!!
            assertEquals(f.absolutePath, r.filePath)
            assertEquals("file:${f.absolutePath}", r.videoId)
            assertEquals("The Big Film 2019", r.title)
        }
        assertNull("not there", Opening.film(File(f.parentFile, "other.mkv").path))
        assertNull("a folder", Opening.film(f.parent))
    }

    @Test fun aVideosAddressPlaysAndATitlesPageIsLookedUp() {
        val video = Opening.film("http://127.0.0.1:8766/film.m3u8")!!
        assertEquals("http://127.0.0.1:8766/film.m3u8", video.stream!!.url)
        assertEquals("url:http://127.0.0.1:8766/film.m3u8", video.videoId)
        assertEquals("http://127.0.0.1:8766/channel", Opening.film("http://127.0.0.1:8766/channel")!!.stream!!.url)
        assertEquals("https://files.example.com/The.Big.Film.2019.mkv?key=1", Opening.film("https://files.example.com/The.Big.Film.2019.mkv?key=1")!!.stream!!.url)
        for (page in listOf(
            "https://www.imdb.com/title/tt0111161/", "https://letterboxd.com/film/parasite-2019/", "https://www.themoviedb.org/movie/496243-parasite",
            "https://v3-cinemeta.strem.io/manifest.json", "stremio:///detail/movie/tt0111161", "stremio://v3-cinemeta.strem.io/manifest.json",
            "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=The.Big.Film.2019",
        )) assertNull(page, Opening.film(page))
    }

    private val exe = "C:\\Users\\Zoë B\\AppData\\Local\\Kinostash\\Kinostash.exe"
    private val ours = "\"$exe\" \"%1\""

    @Test fun windowsIsToldWhatKinostashOpens() {
        val none = WindowsLinks.values(exe, emptyList())
        assertTrue("other programs' links are left alone", none.none { it.key.startsWith("Software\\Classes\\magnet") || it.key.startsWith("Software\\Classes\\stremio") })
        assertTrue(none.any { it.key == "Software\\Classes\\Kinostash.Link\\shell\\open\\command" && it.text == ours })
        assertTrue(none.any { it.key == "Software\\Classes\\.mkv\\OpenWithProgids" && it.name == "Kinostash.Video" })
        assertTrue(none.any { it.key == "Software\\RegisteredApplications" && it.name == "Kinostash" && it.text == "Software\\Kinostash\\Capabilities" })
        val magnet = WindowsLinks.values(exe, listOf("magnet")) - none.toSet()
        assertEquals(setOf("Software\\Classes\\magnet", "Software\\Classes\\magnet\\DefaultIcon", "Software\\Classes\\magnet\\shell\\open\\command"), magnet.map { it.key }.toSet())
        assertTrue(magnet.any { it.name == "URL Protocol" })
        assertEquals(ours, magnet.single { it.key.endsWith("command") }.text)
        // No value is there twice (they'd be written over and over).
        assertEquals(WindowsLinks.values(exe, WindowsLinks.SCHEMES).size, WindowsLinks.values(exe, WindowsLinks.SCHEMES).distinctBy { it.key to it.name }.size)
    }

    @Test fun linksOfOtherProgramsStayTheirs() {
        val there = setOf("C:\\Program Files\\qBittorrent\\qbittorrent.exe", "C:\\Program Files\\Tixati\\tixati.exe")
        fun free(mine: String?, all: String?) = WindowsLinks.free(exe, mine, all) { it in there }
        assertTrue("nobody's", free(null, null))
        assertTrue("ours already", free(ours, null))
        assertFalse("another one's, for this person", free("\"C:\\Program Files\\qBittorrent\\qbittorrent.exe\" \"%1\"", null))
        assertFalse("another one's, for everybody", free(null, "C:\\Program Files\\Tixati\\tixati.exe %1"))
        assertFalse("put there after ours", free(ours, "\"C:\\Program Files\\qBittorrent\\qbittorrent.exe\" \"%1\""))
        assertTrue("one that's been uninstalled", free("\"C:\\Program Files\\Gone\\gone.exe\" \"%1\"", ""))
    }

    @Test fun theProgramInACommand() {
        assertEquals("C:\\Program Files\\qBittorrent\\qbittorrent.exe", WindowsLinks.program("\"C:\\Program Files\\qBittorrent\\qbittorrent.exe\" \"%1\""))
        assertEquals("C:\\Program Files\\Tixati\\tixati.exe", WindowsLinks.program("C:\\Program Files\\Tixati\\tixati.exe %1"))
        assertEquals("C:\\Tools\\t.exe", WindowsLinks.program("C:\\Tools\\t %1"))
    }

    @Test fun startedAgainWithTheFilmThatWasOnOnly() {
        assertEquals(listOf("/a/film.mkv"), CrashGuard.reopen(listOf("/a/film.mkv"), "/a/film.mkv"))
        assertEquals(emptyList<String>(), CrashGuard.reopen(listOf("magnet:?xt=urn:btih:abc"), null))
    }
}
