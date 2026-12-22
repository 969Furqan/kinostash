package app.kinostash.desktop

import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.Profiles
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Each person's history, library and Stremio sign-in are their own; addons and settings are the device's. */
class ProfilesTest {
    private fun entry(id: String, pos: Long) = WatchEntry(id, "tt1", "movie", "A", null, null, pos, 6_000_000, 1)

    @Test fun personalDataIsSeparate() {
        val device = TestPlatform("profiles")
        val profiles = Profiles(device)
        assertEquals(listOf(Profiles.MAIN), profiles.all.map { it.id })
        val main = profiles.platformFor()
        // The first profile keeps the app's original files: nothing moves for one-person devices.
        assertEquals(device.filesDir, main.profileDir)
        WatchHistory(main).update(entry("tt1", 1_000_000), force = true)
        Library(main).add(LibraryItem("tt1", "movie", "A", null, 1))

        val anna = profiles.add("  Anna  ")
        assertEquals("Anna", anna.name)
        val annaP = profiles.platformFor(anna)
        assertTrue(annaP.profileDir.path.endsWith("profiles/${anna.id}"))
        assertTrue(WatchHistory(annaP).entries.value.isEmpty())
        assertTrue(Library(annaP).items.value.isEmpty())
        // Back to the first profile: still there.
        assertEquals(1, WatchHistory(profiles.platformFor()).entries.value.size)

        // Personal settings stores are separate; device ones are shared.
        annaP.prefs("stremio_account").edit().putString("authKey", "anna").commit()
        assertEquals(null, main.prefs("stremio_account").getString("authKey", null))
        annaP.prefs("settings").edit().putString("relay_url", "x").commit()
        assertEquals("x", main.prefs("settings").getString("relay_url", null))
    }

    @Test fun removeDeletesTheirDataOnly() {
        val device = TestPlatform("profiles2")
        val profiles = Profiles(device)
        val bo = profiles.add("Bo")
        WatchHistory(profiles.platformFor(bo)).update(entry("tt9", 2_000_000), force = true)
        assertEquals(setOf("tt9"), profiles.inProgressElsewhere()) // Bo is partway through tt9
        val dir = profiles.platformFor(bo).profileDir
        assertTrue(File(dir, "watch_history.json").exists())
        profiles.remove(Profiles.MAIN) // the first profile can't be removed
        assertEquals(2, profiles.all.size)
        profiles.remove(bo.id)
        assertEquals(1, profiles.all.size)
        assertFalse(dir.exists())
        assertTrue(profiles.inProgressElsewhere().isEmpty())
    }

    /** Reading someone's history keeps a safety copy of it, a moment later: not once they're gone. */
    @Test fun nothingComesBackAfterRemoving() {
        val device = TestPlatform("profiles3")
        val profiles = Profiles(device)
        repeat(60) {
            val bo = profiles.add("Bo")
            WatchHistory(profiles.platformFor(bo)).update(entry("tt9", 2_000_000), force = true)
            assertEquals(setOf("tt9"), profiles.inProgressElsewhere())
            profiles.remove(bo.id)
        }
        Thread.sleep(500)
        assertEquals(emptyList<String>(), File(device.filesDir, "profiles").list().orEmpty().toList())
    }
}
