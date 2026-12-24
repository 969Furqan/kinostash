package app.kinostash.desktop

import app.kinostash.android.data.Backup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackupTest {
    @Test fun roundTripKeepsDataAndSettingTypes() {
        val phone = TestPlatform("backup-from")
        File(phone.filesDir, "library.json").writeText("""[{"id":"tt1"},{"id":"tt2"}]""")
        File(phone.filesDir, "watch_history.json").writeText("""[{"videoId":"tt1"}]""")
        phone.prefs("settings").edit().putBoolean("auto_skip_intro", true).putInt("seek_step", 15).putString("quality", "1080p").apply()
        phone.prefs("downloads").edit().putLong("speed_limit", 5L shl 20).putStringSet("x", setOf("a", "b")).apply()
        phone.prefs("stremio_account").edit().putString("token", "SECRET").apply() // never backed up
        val text = Backup.export(phone, now = 1_700_000_000_000)
        assertFalse(text.contains("SECRET"))

        val sum = Backup.summary(text)!!
        assertEquals(2, sum.libraryItems); assertEquals(1, sum.historyItems); assertEquals(1_700_000_000_000, sum.created)

        val laptop = TestPlatform("backup-to")
        laptop.prefs("settings").edit().putString("stale", "gone").apply()
        assertTrue(Backup.restore(laptop, text))
        assertEquals("""[{"id":"tt1"},{"id":"tt2"}]""", File(laptop.filesDir, "library.json").readText())
        val s = laptop.prefs("settings")
        assertTrue(s.getBoolean("auto_skip_intro", false)); assertEquals(15, s.getInt("seek_step", 0)); assertEquals("1080p", s.getString("quality", null))
        assertFalse(s.contains("stale")) // a restored store is replaced as a whole
        assertEquals(5L shl 20, laptop.prefs("downloads").getLong("speed_limit", 0))
        assertEquals(setOf("a", "b"), laptop.prefs("downloads").getStringSet("x", null))
        assertFalse(laptop.prefs("stremio_account").contains("token"))
    }

    /** Made while a film plays: it has where you are in it, and restored elsewhere it isn't mixed with what played there. */
    @Test fun madeInTheMiddleOfAFilm() {
        val now = System.currentTimeMillis() // (all in the same moment, even)
        fun at(id: String, minutes: Int) = app.kinostash.android.data.WatchEntry(id, id, "movie", id, null, null, minutes * 60_000L, 6_000_000, now)
        val laptop = TestPlatform("backup-playing"); app.kinostash.android.Core.init(laptop)
        // (The list is on the disk already when it goes on: then only the place in it is written, next to the list.)
        listOf(10, 11, 12).forEach { app.kinostash.android.Core.history.update(at("ttbackup1", it)); app.kinostash.android.Core.history.flush() }
        val text = Backup.export(laptop)
        assertEquals(1, Backup.summary(text)!!.historyItems)

        val phone = TestPlatform("backup-playing-to"); val there = app.kinostash.android.data.WatchHistory(phone)
        there.update(at("ttbackup2", 5)); there.update(at("ttbackup2", 6)); there.flush()
        assertTrue(File(phone.profileDir, "watching.json").exists())
        assertTrue(Backup.restore(phone, text))
        assertEquals(mapOf("ttbackup1" to 12 * 60_000L), app.kinostash.android.data.WatchHistory(phone).entries.value.associate { it.videoId to it.positionMs })
    }

    @Test fun windowsBackupsStoreText() {
        // Windows keeps every setting as text; the backup carries it as text and Android reads it forgivingly.
        val text = """{"kinostash_backup":1,"created":1,"from":"Windows 11","version":"0.21.91","files":{},
            "prefs":{"settings":{"seek_step":{"t":"s","v":"20"},"swipe_volume":{"t":"s","v":"false"}}}}"""
        val p = TestPlatform("backup-win")
        assertTrue(Backup.restore(p, text))
        assertEquals("20", p.prefs("settings").getString("seek_step", null))
        assertEquals("Windows 11", Backup.summary(text)!!.from)
    }

    @Test fun rejectsOtherFiles() {
        assertNull(Backup.summary("""{"hello":1}"""))
        assertNull(Backup.summary("not json"))
        assertFalse(Backup.restore(TestPlatform("backup-bad"), """{"kinostash_backup":99}"""))
        assertTrue(Backup.fileName(0).startsWith("kinostash-backup-1970"))
    }
}
