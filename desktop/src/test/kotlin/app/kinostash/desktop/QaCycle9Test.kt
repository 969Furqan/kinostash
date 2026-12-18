package app.kinostash.desktop

import app.kinostash.android.data.Backup
import app.kinostash.android.data.CalendarExport
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.ListImport
import app.kinostash.android.data.Profiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QaCycle9Test {
    /** A backup with one bad entry is refused before anything is touched. */
    @Test fun badBackupChangesNothing() {
        val p = TestPlatform("restore")
        Library(p).add(LibraryItem("tt1", "movie", "Kept", null, 1))
        val before = File(p.profileDir, "library.json").readText()
        val good = JSONObject(Backup.export(p))
        good.getJSONObject("files").put("library.json", JSONArray().put(1).toString())
        val bad = JSONObject(good.toString()).also { it.getJSONObject("files").put("watch_history.json", JSONArray()) }
        assertFalse(Backup.restore(p, bad.toString()))
        assertEquals(before, File(p.profileDir, "library.json").readText())
        assertFalse(Backup.restore(p, """{"kinostash_backup":1,"files":{"library.json":{"x":1}}}"""))
        assertTrue(p.filesDir.listFiles()!!.none { it.name.endsWith(".restore") || it.name.endsWith(".before-restore") })
        // A good one still restores.
        assertTrue(Backup.restore(p, good.toString()))
        assertEquals("[1]", File(p.profileDir, "library.json").readText())
        assertTrue(p.filesDir.listFiles()!!.none { it.name.endsWith(".restore") || it.name.endsWith(".before-restore") })
    }

    @Test fun removingAnUnknownProfileDeletesNothing() {
        val device = TestPlatform("profiles")
        val profiles = Profiles(device)
        val anna = profiles.add("Anna")
        Library(profiles.platformFor(anna)).add(LibraryItem("tt1", "movie", "Hers", null, 1))
        listOf("", "..", "../..", "x/..", "nobody").forEach { profiles.remove(it) }
        assertEquals(listOf("tt1"), Library(profiles.platformFor(anna)).items.value.map { it.id })
        assertTrue(device.filesDir.isDirectory)
    }

    @Test fun calendarNeverSplitsACharacter() {
        val name = "Show " + "🎬".repeat(40) + " Ünïcödé"
        val ics = CalendarExport.ics(listOf(EpisodeRelease("tt1", name, null, "tt1:1:1", 1, 1, "Ep 🎬🎬", System.currentTimeMillis() + 86_400_000)), System.currentTimeMillis())
        ics.split("\r\n").forEach { line ->
            assertTrue("too long: $line", line.toByteArray(Charsets.UTF_8).size <= 75)
            assertFalse("split emoji: $line", line.isNotEmpty() && (Character.isHighSurrogate(line.last()) || Character.isLowSurrogate(line.trimStart().firstOrNull() ?: 'a') && line.startsWith(" ")))
        }
        assertTrue(ics.replace("\r\n ", "").contains("🎬".repeat(40)))
    }

    @Test fun libraryCsvHasNoFormulas() {
        val csv = ListImport.export(listOf(
            LibraryItem("tt0000001", "movie", "=HYPERLINK(\"http://x\",\"Click\")", null, 1),
            LibraryItem("tt0000002", "movie", "+1", null, 1),
            LibraryItem("tt0000003", "movie", "Normal, with comma", null, 1),
        ))
        val rows = ListImport.csvRows(csv).drop(1).map { it[2] }
        assertEquals(listOf("'=HYPERLINK(\"http://x\",\"Click\")", "'+1", "Normal, with comma"), rows)
    }
}
