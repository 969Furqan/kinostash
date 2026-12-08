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
