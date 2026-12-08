package app.kinostash.android

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsRestoreTest {
    @Test fun textFromAWindowsBackupReadsAsNumbersAndSwitches() {
        val prefs = AndroidPlatform(ApplicationProvider.getApplicationContext()).prefs("restore-test")
        prefs.edit().putString("seek_step", "20").putString("swipe_volume", "false").putString("limit", "5242880").putString("set", "a\u0001b").commit()
        assertEquals(20, prefs.getInt("seek_step", 10))
        assertEquals(false, prefs.getBoolean("swipe_volume", true))
        assertEquals(5_242_880L, prefs.getLong("limit", 0))
        assertEquals(setOf("a", "b"), prefs.getStringSet("set", null))
        prefs.edit().putInt("n", 3).commit()
        assertEquals("3", prefs.getString("n", null)) // and typed values still read as text when asked
        assertEquals(3L, prefs.getLong("n", 0))
    }
}
