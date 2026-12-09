package app.kinostash.desktop

import app.kinostash.android.ui.Appearance
import app.kinostash.android.ui.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePresetTest {
    @Test fun presetsAreDistinctAndApply() {
        assertEquals(ThemePreset.entries.size, ThemePreset.entries.map { it.accent to it.background }.toSet().size)
        val a = Appearance.accent; val b = Appearance.background
        try {
            ThemePreset.OCEAN.apply()
            assertTrue(ThemePreset.OCEAN.selected)
            assertEquals(listOf(ThemePreset.OCEAN), ThemePreset.entries.filter { it.selected })
        } finally { Appearance.accent = a; Appearance.background = b }
    }
}
