package app.kinostash.desktop

import app.kinostash.android.ui.SettingsIndex
import app.kinostash.android.ui.SettingsPage
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class SettingsIndexTest {
    @Test fun everyPageCanBeFound() {
        assertEquals(SettingsPage.entries.toSet(), SettingsIndex.ENTRIES.map { it.page }.toSet())
    }

    @Test fun keywordsAndPageTitlesMatch() {
        assertEquals(listOf(SettingsPage.GENERAL, SettingsPage.DOWNLOADS), SettingsIndex.search("mobile data").map { it.page })
        assertTrue(SettingsIndex.search("subtitle delay").any { it.label == "Subtitle timing" })
        assertTrue(SettingsIndex.search("VLC").any { it.page == SettingsPage.PLAYER })
        assertEquals(emptyList<SettingsIndex.Entry>(), SettingsIndex.search("   "))
        assertEquals(emptyList<SettingsIndex.Entry>(), SettingsIndex.search("zzzz"))
    }
}
